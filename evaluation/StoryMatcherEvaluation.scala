package news
import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions._
import org.apache.spark.ml.feature.MinHashLSH
import org.apache.spark.util.SizeEstimator

object StoryMatcherEvaluation {
  case class EvaluationResult(
                               totalArticles: Long,
                               totalPossiblePairs: Long,
                               exactMatches: Long,
                               lshCandidates: Long,
                               truePositives: Long,
                               falsePositives: Long,
                               falseNegatives: Long,
                               precision: Double,
                               recall: Double,
                               exactRuntimeMs: Long,
                               lshRuntimeMs: Long,
                               estimatedExactResultBytes: Long,
                               estimatedLshResultBytes: Long,
                               candidateReductionPercent: Double,
                               similarityThreshold: Double,
                               numHashTables: Int,
                               numFeatures: Int
                             )

  private def estimateColumnMemoryBytes(
                                         df: DataFrame,
                                         column: String
                                       ): Long = {

    df.select(col(column))
      .collect()
      .iterator
      .map { row =>
        val value = row.get(0)

        if (value == null) 0L
        else SizeEstimator.estimate(value.asInstanceOf[AnyRef])
      }
      .sum
  }

  def evaluate(
                articles: DataFrame,
                similarityThreshold: Double = 0.40,
                numHashTables: Int = 5,
                numFeatures: Int = 262144
              ): EvaluationResult = {

    require(
      similarityThreshold > 0.0 && similarityThreshold <= 1.0,
      "similarityThreshold must be between 0 and 1"
    )

    require(numHashTables > 0, "numHashTables must be positive")
    require(numFeatures > 0, "numFeatures must be positive")

    val input = articles
      .select("articleId", "title", "text")
      .filter(
        col("articleId").isNotNull &&
          col("title").isNotNull &&
          col("text").isNotNull
      )
      .dropDuplicates("articleId")

    val totalArticles = input.count()
    val totalPossiblePairs =
      totalArticles * (totalArticles - 1L) / 2L

    if (totalArticles < 2) {
      return EvaluationResult(
        totalArticles,
        totalPossiblePairs,
        0L,
        0L,
        0L,
        0L,
        0L,
        0.0,
        0.0,
        0L,
        0L,
        0L,
        0L,
        0.0,
        similarityThreshold,
        numHashTables,
        numFeatures
      )
    }

    val featured = StoryMatcher
      .prepareFeatures(input, numFeatures)
      .cache()

    featured.count()

    val left = featured.select(
      col("articleId").as("articleIdA"),
      col("tokens").as("tokensA")
    )

    val right = featured.select(
      col("articleId").as("articleIdB"),
      col("tokens").as("tokensB")
    )

    val exactPairs = left
      .crossJoin(right)
      .filter(col("articleIdA") < col("articleIdB"))
      .withColumn(
        "intersectionSize",
        size(array_intersect(col("tokensA"), col("tokensB")))
      )
      .withColumn(
        "unionSize",
        size(array_union(col("tokensA"), col("tokensB")))
      )
      .withColumn(
        "similarity",
        col("intersectionSize").cast("double") /
          col("unionSize").cast("double")
      )
      .filter(col("similarity") >= similarityThreshold)
      .select("articleIdA", "articleIdB")
      .dropDuplicates()
      .cache()

    val exactStart = System.nanoTime()
    val exactMatches = exactPairs.count()
    val exactRuntimeMs =
      (System.nanoTime() - exactStart) / 1000000L

    val lshStart = System.nanoTime()
    val model = new MinHashLSH()
      .setInputCol("features")
      .setOutputCol("hashes")
      .setNumHashTables(numHashTables)
      .fit(featured)

    val maxDistance = 1.0 - similarityThreshold
    val lshCandidatesDF = model
      .approxSimilarityJoin(
        featured,
        featured,
        maxDistance,
        "distance"
      )
      .select(
        col("datasetA.articleId").as("articleIdA"),
        col("datasetB.articleId").as("articleIdB")
      )
      .filter(col("articleIdA") < col("articleIdB"))
      .dropDuplicates()
      .cache()

    val lshCandidates = lshCandidatesDF.count()

    val lshRuntimeMs =
      (System.nanoTime() - lshStart) / 1000000L

    val truePositives = lshCandidatesDF
      .join(
        exactPairs,
        Seq("articleIdA", "articleIdB"),
        "inner"
      )
      .count()

    val falsePositives = lshCandidatesDF
      .join(
        exactPairs,
        Seq("articleIdA", "articleIdB"),
        "left_anti"
      )
      .count()

    val falseNegatives = exactPairs
      .join(
        lshCandidatesDF,
        Seq("articleIdA", "articleIdB"),
        "left_anti"
      )
      .count()

    val precision =
      if (truePositives + falsePositives == 0L) 0.0
      else truePositives.toDouble /
        (truePositives + falsePositives)

    val recall =
      if (truePositives + falseNegatives == 0L) 0.0
      else truePositives.toDouble /
        (truePositives + falseNegatives)

    val estimatedExactBytes =
      estimateColumnMemoryBytes(featured, "tokens")

    val lshFeatures = model.transform(featured)

    val estimatedLshBytes =
      estimateColumnMemoryBytes(lshFeatures, "hashes")

    val candidateReduction =
      if (totalPossiblePairs == 0L) 0.0
      else {
        (1.0 - lshCandidates.toDouble /
          totalPossiblePairs.toDouble) * 100.0
      }

    featured.unpersist()
    exactPairs.unpersist()
    lshCandidatesDF.unpersist()

    EvaluationResult(
      totalArticles,
      totalPossiblePairs,
      exactMatches,
      lshCandidates,
      truePositives,
      falsePositives,
      falseNegatives,
      precision,
      recall,
      exactRuntimeMs,
      lshRuntimeMs,
      estimatedExactBytes,
      estimatedLshBytes,
      candidateReduction,
      similarityThreshold,
      numHashTables,
      numFeatures
    )
  }

  def printReport(result: EvaluationResult): Unit = {

    println("\n========== MinHash LSH evaluation ==========")

    println("\n--- dataset ---")
    println(s"total articles: ${result.totalArticles}")
    println(s"total possible pairs: ${result.totalPossiblePairs}")

    println("\n--- configuration ---")
    println(s"similarity threshold: ${result.similarityThreshold}")
    println(s"number of hash tables: ${result.numHashTables}")
    println(s"number of features: ${result.numFeatures}")

    println("\n--- Exact Jaccard vs LSH ---")
    println(s"Exact matching pairs: ${result.exactMatches}")
    println(s"LSH returned pairs: ${result.lshCandidates}")

    println("\n--- classification ---")
    println(s"true positives: ${result.truePositives}")
    println(s"false positives: ${result.falsePositives}")
    println(s"false negatives: ${result.falseNegatives}")

    println("\n--- quality ---")
    println(
      f"precision against exact token Jaccard: ${result.precision * 100}%.2f%%"
    )
    println(
      f"recall against exact token Jaccard: ${result.recall * 100}%.2f%%"
    )

    println("\n--- Performance ---")
    println(s"Exact Jaccard runtime: ${result.exactRuntimeMs} ms")
    println(s"LSH runtime: ${result.lshRuntimeMs} ms")

    println(
      f"Pair-result reduction vs all possible pairs: ${result.candidateReductionPercent}%.2f%%"
    )

    println("\n--- Estimated Feature Memory ---")
    println(
      s"Exact Jaccard token representation: ${result.estimatedExactResultBytes} bytes"
    )
    println(
      s"MinHash LSH signature representation: ${result.estimatedLshResultBytes} bytes"
    )
    println(
      "Note: These are JVM object memory estimates for feature representations, not total Spark memory usage."
    )
  }
}
