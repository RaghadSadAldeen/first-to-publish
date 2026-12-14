package news
import org.apache.spark.sql.SparkSession
import org.apache.spark.sql.Encoders
import org.apache.spark.sql.functions._
import java.nio.file.{Files, Paths}
import java.nio.charset.StandardCharsets
import scala.collection.JavaConverters._

object StoryMatcherEvaluationRunner {
  def main(args: Array[String]): Unit = {

    val dataPath =
      if (args.nonEmpty) args(0)
      else "data/prepared/news_jan_mar_2021"

    val spark = SparkSession.builder()
      .appName("StoryMatcherEvaluation")
      .master("local[*]")
      .config("spark.sql.session.timeZone", "UTC")
      .getOrCreate()

    spark.sparkContext.setLogLevel("WARN")

    try {
      println("Reading prepared news articles...")

      val path = Paths.get(dataPath)

      require(Files.exists(path), s"Path not found: $dataPath")

      val stream = Files.walk(path)

      val jsonLines = try {
        stream.iterator().asScala
          .filter(file => Files.isRegularFile(file))
          .filter(file => file.getFileName.toString.startsWith("part-"))
          .flatMap(file =>
            Files.readAllLines(file, StandardCharsets.UTF_8).asScala
          )
          .filter(_.trim.nonEmpty)
          .toList
      } finally {
        stream.close()
      }

      require(jsonLines.nonEmpty, "No JSON records found.")

      val jsonDataset =
        spark.createDataset(jsonLines)(Encoders.STRING)

      val articles = spark.read.json(jsonDataset).cache()

      val totalArticles = articles.count()

      println(s"articles loaded: $totalArticles")
      articles.printSchema()
      println("\nStarting MinHash LSH evaluation...")

      val evaluationResult = StoryMatcherEvaluation.evaluate(
        articles = articles,
        similarityThreshold = 0.40,
        numHashTables = 5,
        numFeatures = 262144
      )

      StoryMatcherEvaluation.printReport(evaluationResult)

      println("\n==== story assignment test ====")

      val previous = StoryMatcher.emptyPreviousArticles(articles)
      val result = StoryMatcher.matchBatch(
        incomingArticles = articles,
        previousArticles = previous,
        similarityThreshold = 0.40,
        numHashTables = 5,
        numFeatures = 262144
      )

      val inputCount =
        articles.select("articleId").distinct().count()

      val assignedCount = result.articles.count()

      val missingStoryIds = result.articles
        .filter(col("storyId").isNull)
        .count()

      val duplicateArticles = result.articles
        .groupBy("articleId")
        .count()
        .filter(col("count") > 1)
        .count()

      val totalStories = result.articles
        .select("storyId")
        .distinct()
        .count()

      println(s"input unique articles: $inputCount")
      println(s"assigned articles: $assignedCount")
      println(s"articles without storyId: $missingStoryIds")
      println(s"duplicate article IDs: $duplicateArticles")
      println(s"total assigned stories: $totalStories")
      println(s"matched pairs: ${result.matchedPairs.count()}")

      require(
        inputCount == assignedCount, "Some articles were not assigned"
      )

      require(
        missingStoryIds == 0, "some articles have null storyId"
      )

      require(
        duplicateArticles == 0, "duplicate article IDs found"
      )

      require(
        totalStories > 0, "no stories were created"
      )

      println("FIRST BATCH TEST PASSED")

      println("\n========== Previous Story Test ==========")
      println("========== Conflicting Stories Test ==========")

      val seed = articles.limit(1)
      val oldA = seed
        .withColumn("articleId", lit("test-old-A"))
        .withColumn("storyId", lit("test-story-A"))

      val oldB = seed
        .withColumn("articleId", lit("test-old-B"))
        .withColumn("storyId", lit("test-story-B"))

      val newArticle = seed
        .withColumn("articleId", lit("test-new"))
        .drop("storyId")

      val previousStories = oldA.unionByName(oldB)

      val conflictResult = StoryMatcher.matchBatch(
        incomingArticles = newArticle,
        previousArticles = previousStories,
        similarityThreshold = 0.40,
        numHashTables = 5,
        numFeatures = 262144
      )

      val assignedOldA = conflictResult.allArticles
        .filter(col("articleId") === "test-old-A")
        .select("storyId").first().getAs[String]("storyId")

      val assignedOldB = conflictResult.allArticles
        .filter(col("articleId") === "test-old-B")
        .select("storyId").first().getAs[String]("storyId")

      val assignedNew = conflictResult.articles
        .select("storyId").first().getAs[String]("storyId")

      println(s"Old A storyId: $assignedOldA")
      println(s"Old B storyId: $assignedOldB")
      println(s"New article storyId: $assignedNew")

      require(assignedOldA == "test-story-A", "Old story A was changed!")
      require(assignedOldB == "test-story-B", "Old story B was changed!")
      require(assignedOldA != assignedOldB, "two different existing stories were merged!")
      require(assignedNew == assignedOldA || assignedNew == assignedOldB, "new article was not assigned to either matching existing story!")

      println("CONFLICTING STORIES TEST PASSED")

      conflictResult.candidatePairs.unpersist()
      conflictResult.matchedPairs.unpersist()

      println("===== Matched Article Pairs Review ======")

      val pairReview = result.matchedPairs
        .join(
          articles.select(
            col("articleId").as("idA"),
            col("title").as("titleA"),
            col("source").as("sourceA"),
            col("url").as("urlA")
          ),
          result.matchedPairs("articleIdA") === col("idA")
        )
        .join(
          articles.select(
            col("articleId").as("idB"),
            col("title").as("titleB"),
            col("source").as("sourceB"),
            col("url").as("urlB")
          ),
          result.matchedPairs("articleIdB") === col("idB")
        )
        .select(
          col("titleA"),
          col("sourceA"),
          col("urlA"),
          col("titleB"),
          col("sourceB"),
          col("urlB"),
          col("jaccardSimilarity")
        )
        .orderBy(desc("jaccardSimilarity"))

      pairReview.show(50, truncate = false)
      val matchedPair = result.matchedPairs
        .orderBy(desc("jaccardSimilarity"))
        .first()

      val articleA =
        matchedPair.getAs[String]("articleIdA")

      val articleB =
        matchedPair.getAs[String]("articleIdB")

      val previousStory = result.allArticles
        .filter(col("articleId") === articleA)
        .cache()

      val incomingArticle = articles
        .filter(col("articleId") === articleB)

      val oldStoryId = previousStory
        .select("storyId")
        .first()
        .getAs[String]("storyId")

      val secondResult = StoryMatcher.matchBatch(
        incomingArticles = incomingArticle,
        previousArticles = previousStory,
        similarityThreshold = 0.40,
        numHashTables = 5,
        numFeatures = 262144
      )

      val newStoryId = secondResult.articles
        .select("storyId")
        .first()
        .getAs[String]("storyId")

      println(s"Previous storyId: $oldStoryId")
      println(s"New article storyId: $newStoryId")

      require(
        oldStoryId == newStoryId,
        "The new article did not preserve the previous storyId!"
      )

      println("PREVIOUS STORY TEST PASSED")

      result.candidatePairs.unpersist()
      result.matchedPairs.unpersist()
      secondResult.candidatePairs.unpersist()
      secondResult.matchedPairs.unpersist()

      previousStory.unpersist()
      articles.unpersist()

      println("\n=====ALL STORY MATCHER TESTS PASSED ====")

    } finally {
      spark.stop()
    }
  }
}