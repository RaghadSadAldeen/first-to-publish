package news
import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions._
import org.apache.spark.sql.types._
import org.apache.spark.ml.feature.{HashingTF, MinHashLSH, RegexTokenizer, StopWordsRemover}
import scala.collection.mutable
import java.sql.Timestamp

object StoryMatcher {
  case class MatchResult(
                          articles: DataFrame,
                          allArticles: DataFrame,
                          candidatePairs: DataFrame,
                          matchedPairs: DataFrame
                        )

  private case class ArticleNode(
                                  articleId: String,
                                  isExisting: Boolean,
                                  storyId: String,
                                  publishedAt: Timestamp
                                )

  private class UnionFind(nodes: Seq[ArticleNode]) {
    private val parent = mutable.Map[String, String]()
    private val storyIds = mutable.Map[String, Set[String]]()

    nodes.foreach { node =>
      parent(node.articleId) = node.articleId
      storyIds(node.articleId) =
        if (node.isExisting && node.storyId != null) Set(node.storyId)
        else Set.empty[String]
    }

    def find(id: String): String = {
      if (parent(id) != id) parent(id) = find(parent(id))
      parent(id)
    }

    def union(id1: String, id2: String): Unit = {
      val root1 = find(id1)
      val root2 = find(id2)

      if (root1 != root2) {
        val combinedIds = storyIds(root1) ++ storyIds(root2)
        if (combinedIds.size <= 1) {
          parent(root2) = root1
          storyIds(root1) = combinedIds
        }
      }
    }
  }

  def emptyPreviousArticles(articles: DataFrame): DataFrame = {
    articles.limit(0)
      .withColumn("storyId", lit(null).cast(StringType))
      .select("storyId", "articleId", "source", "title", "text", "url", "publishedAt")
  }

  private[news] def prepareFeatures(
                                     articles: DataFrame,
                                     numFeatures: Int
                                   ): DataFrame = {

    val withUrl =
      if (articles.columns.contains("url")) {
        articles
          .withColumn(
            "normalizedUrl",
            regexp_replace(
              regexp_replace(
                regexp_replace(
                  regexp_replace(
                    lower(trim(col("url"))),
                    "(?i)^https?://", ""
                  ),
                  "^(www\\.|amp\\.)+", ""
                ),
                "^([^/]*\\.)?bbc\\.co\\.uk", "bbc.com"
              ),
              "[?#].*$", ""
            )
          )
          .withColumn(
            "normalizedUrl",
            regexp_replace(col("normalizedUrl"), "/+$", "")
          )
      } else {
        articles.withColumn("normalizedUrl", lit(""))
      }

    val prepared = withUrl
      .withColumn(
        "cleanTitle",
        regexp_replace(
          col("title"),
          "(?i)\\s+-\\s+(the guardian|sky news|bbc news)$",
          ""
        )
      )
      .withColumn(
        "cleanText",
        regexp_replace(col("text"), "\\[\\+\\d+ chars\\]", " ")
      )
      .withColumn(
        "cleanText",
        regexp_replace(col("cleanText"), "<[^>]+>", " ")
      )
      .withColumn(
        "content",
        concat_ws(" ", col("cleanTitle"), col("cleanText"))
      )

    val tokenizer = new RegexTokenizer()
      .setInputCol("content")
      .setOutputCol("rawTokens")
      .setPattern("\\W+")
      .setToLowercase(true)
      .setMinTokenLength(2)

    val tokenized = tokenizer.transform(prepared)

    val remover = new StopWordsRemover()
      .setInputCol("rawTokens")
      .setOutputCol("filteredTokens")

    val filtered = remover.transform(tokenized)

    val withTokens = filtered.withColumn(
      "tokens",
      when(
        size(col("filteredTokens")) === 0,
        array(concat(lit("__empty_"), col("articleId")))
      ).otherwise(array_distinct(col("filteredTokens")))
    )

    new HashingTF()
      .setInputCol("tokens")
      .setOutputCol("features")
      .setNumFeatures(numFeatures)
      .setBinary(true)
      .transform(withTokens)
  }

  def matchBatch(
                  incomingArticles: DataFrame,
                  previousArticles: DataFrame,
                  similarityThreshold: Double = 0.25,
                  numHashTables: Int = 5,
                  numFeatures: Int = 262144,
                  maxHoursApart: Double = 48.0
                ): MatchResult = {

    require(
      similarityThreshold > 0.0 && similarityThreshold <= 1.0,
      "similarityThreshold must be between 0 and 1"
    )

    val articleColumns = Seq(
      "articleId", "source", "title", "text", "url", "publishedAt"
    )

    // Accept publishedAt as string or timestamp
    val previous = previousArticles
      .withColumn("publishedAt", col("publishedAt").cast(TimestampType))

    val incoming = incomingArticles
      .select(articleColumns.map(col): _*)
      .withColumn("publishedAt", col("publishedAt").cast(TimestampType))
      .dropDuplicates("articleId")

    val newArticles = incoming.join(
      previous.select("articleId"),
      Seq("articleId"),
      "left_anti"
    )

    val emptyArticles = newArticles
      .withColumn("storyId", lit(null).cast(StringType))
      .select((articleColumns.map(col) :+ col("storyId")): _*)

    val emptyPairs = incoming.limit(0)
      .select(
        col("articleId").as("articleIdA"),
        col("articleId").as("articleIdB")
      )
      .withColumn("jaccardSimilarity", lit(0.0))

    if (newArticles.limit(1).count() == 0) {
      return MatchResult(emptyArticles, previous, emptyPairs, emptyPairs)
    }

    val oldArticles = previous
      .select((Seq(col("storyId")) ++ articleColumns.map(col)): _*)
      .withColumn("isExisting", lit(true))

    val newArticlesPrepared = newArticles
      .withColumn("storyId", lit(null).cast(StringType))
      .withColumn("isExisting", lit(false))
      .select(
        (Seq(col("storyId")) ++ articleColumns.map(col) ++ Seq(col("isExisting"))): _*
      )

    val combined = oldArticles.unionByName(newArticlesPrepared)
    val featured = prepareFeatures(combined, numFeatures).cache()
    featured.count()

    val lshModel = new MinHashLSH()
      .setInputCol("features")
      .setOutputCol("hashes")
      .setNumHashTables(numHashTables)
      .fit(featured)

    val maxDistance = 1.0 - similarityThreshold
    val lshCandidates = lshModel
      .approxSimilarityJoin(featured, featured, maxDistance, "distance")
      .select(
        col("datasetA.articleId").as("articleIdA"),
        col("datasetB.articleId").as("articleIdB"),
        col("datasetA.tokens").as("tokensA"),
        col("datasetB.tokens").as("tokensB"),
        col("datasetA.isExisting").as("isExistingA"),
        col("datasetB.isExisting").as("isExistingB"),
        col("datasetA.publishedAt").as("publishedAtA"),
        col("datasetB.publishedAt").as("publishedAtB"),
        lit(false).as("sameCanonicalUrl")
      )
      .filter(col("articleIdA") < col("articleIdB"))
      .filter(not(col("isExistingA") && col("isExistingB")))

    val urlCandidates = featured.alias("a")
      .join(
        featured.alias("b"),
        col("a.normalizedUrl") === col("b.normalizedUrl") &&
          col("a.normalizedUrl") =!= "",
        "inner"
      )
      .select(
        col("a.articleId").as("articleIdA"),
        col("b.articleId").as("articleIdB"),
        col("a.tokens").as("tokensA"),
        col("b.tokens").as("tokensB"),
        col("a.isExisting").as("isExistingA"),
        col("b.isExisting").as("isExistingB"),
        col("a.publishedAt").as("publishedAtA"),
        col("b.publishedAt").as("publishedAtB"),
        lit(true).as("sameCanonicalUrl")
      )
      .filter(col("articleIdA") < col("articleIdB"))
      .filter(not(col("isExistingA") && col("isExistingB")))

    val verifiedCandidates = lshCandidates
      .unionByName(urlCandidates)
      .withColumn(
        "hoursApart",
        abs(unix_timestamp(col("publishedAtA")) -
          unix_timestamp(col("publishedAtB"))) / 3600.0
      )
      .filter(
        col("hoursApart").isNotNull &&
          col("hoursApart") <= maxHoursApart
      )
      .withColumn(
        "intersectionSize",
        size(array_intersect(col("tokensA"), col("tokensB")))
      )
      .withColumn(
        "unionSize",
        size(array_union(col("tokensA"), col("tokensB")))
      )
      .withColumn(
        "jaccardSimilarity",
        col("intersectionSize").cast("double") /
          col("unionSize").cast("double")
      )
      .groupBy("articleIdA", "articleIdB")
      .agg(
        max(col("jaccardSimilarity")).as("jaccardSimilarity"),
        max(col("sameCanonicalUrl").cast("int")).as("sameCanonicalUrl")
      )
      .cache()

    val candidatePairs = verifiedCandidates
      .select("articleIdA", "articleIdB", "jaccardSimilarity")
      .cache()

    val matchedPairs = verifiedCandidates
      .filter(
        col("jaccardSimilarity") >= similarityThreshold ||
          col("sameCanonicalUrl") === 1
      )
      .select("articleIdA", "articleIdB", "jaccardSimilarity")
      .cache()

    candidatePairs.count()
    matchedPairs.count()
    verifiedCandidates.unpersist()

    val nodes = featured
      .select("articleId", "isExisting", "storyId", "publishedAt")
      .collect()
      .map { row =>
        // publishedAt is always a Timestamp now
        val publishedTimestamp =
          Option(row.getAs[Timestamp]("publishedAt"))
            .getOrElse(new Timestamp(Long.MaxValue))

        ArticleNode(
          row.getAs[String]("articleId"),
          row.getAs[Boolean]("isExisting"),
          row.getAs[String]("storyId"),
          publishedTimestamp
        )
      }
      .toSeq

    val unionFind = new UnionFind(nodes)

    matchedPairs
      .orderBy(desc("jaccardSimilarity"))
      .collect()
      .foreach { pair =>
        unionFind.union(
          pair.getAs[String]("articleIdA"),
          pair.getAs[String]("articleIdB")
        )
      }

    val mapping = nodes
      .groupBy(node => unionFind.find(node.articleId))
      .values
      .toSeq
      .flatMap { group =>
        val existingIds = group
          .filter(node => node.isExisting && node.storyId != null)
          .map(_.storyId)
          .distinct

        val storyId = existingIds.headOption.getOrElse {
          group.minBy(node =>
            (node.publishedAt.getTime, node.articleId)
          ).articleId
        }
        group.map(node => (node.articleId, storyId))
      }

    val storyMapping = {
      import incomingArticles.sparkSession.implicits._
      mapping.toDF("articleId", "storyId")
    }

    val allMatched = combined
      .drop("storyId")
      .join(storyMapping, Seq("articleId"), "inner")

    val matchedArticles = allMatched
      .filter(not(col("isExisting")))
      .drop("isExisting")
      .select((articleColumns.map(col) :+ col("storyId")): _*)

    val updatedArticles = allMatched
      .drop("isExisting")
      .select((Seq(col("storyId")) ++ articleColumns.map(col)): _*)

    featured.unpersist()

    MatchResult(
      matchedArticles,
      updatedArticles,
      candidatePairs,
      matchedPairs
    )
  }
}
