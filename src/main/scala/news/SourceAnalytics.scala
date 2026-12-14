package news

import org.apache.spark.sql.{DataFrame, SparkSession}
import org.apache.spark.sql.functions._
import org.apache.spark.sql.types._

object SourceAnalytics {

  private val mongoUri =
    sys.env.getOrElse("MONGODB_URI", "mongodb://localhost:27017")

  private val databaseName =
    sys.env.getOrElse("MONGODB_DATABASE", "news_tracker")

  // 1. Read results from MongoDB
  def readFromMongo(spark: SparkSession): DataFrame = {

    val schema = new StructType()
      .add("storyId", StringType)
      .add("sessionStart", TimestampType)
      .add("source", StringType)
      .add("delayMinutes", DoubleType)
      .add("rank", IntegerType)
      .add("sourceCount", LongType)

    spark.read
      .format("mongodb")
      .option("connection.uri", mongoUri)
      .option("database", databaseName)
      .option("collection", "source_delays")
      .schema(schema)
      .load()
  }

  // Prepare one record per source and story session
  def prepareData(df: DataFrame): DataFrame = {

    df.filter(
        col("storyId").isNotNull &&
          col("sessionStart").isNotNull &&
          col("source").isNotNull &&
          length(trim(col("source"))) > 0 &&
          col("delayMinutes").isNotNull &&
          !isnan(col("delayMinutes")) &&
          col("delayMinutes") >= 0 &&
          col("rank") >= 1 &&
          col("sourceCount") >= 1
      )
      .groupBy("storyId", "sessionStart", "source")
      .agg(
        min("delayMinutes").as("delayMinutes"),
        min("rank").as("rank"),
        max("sourceCount").as("sourceCount")
      )
  }

  // 2. Average publication delay for shared stories only
  def averageDelay(df: DataFrame): DataFrame = {

    prepareData(df).createOrReplaceTempView("story_results")

    df.sparkSession.sql("""
      SELECT
        source,
        AVG(
          CASE WHEN sourceCount > 1
          THEN delayMinutes
          END
        ) AS averageDelayMinutes

      FROM story_results
      GROUP BY source
      ORDER BY averageDelayMinutes ASC NULLS LAST,
               source ASC
    """)
  }

  // 3. Number of times each source published first
  def firstPublisherCount(df: DataFrame): DataFrame = {

    prepareData(df).createOrReplaceTempView("story_results")

    df.sparkSession.sql("""
      SELECT
        source,
        SUM(CASE WHEN rank = 1 THEN 1 ELSE 0 END)
          AS firstCount

      FROM story_results
      GROUP BY source
      ORDER BY firstCount DESC, source ASC
    """)
  }

  // 4. Source ranking, median and first percentage
  // Delay metrics are calculated using shared stories only
  def sourceRanking(df: DataFrame): DataFrame = {

    prepareData(df).createOrReplaceTempView("story_results")

    df.sparkSession.sql("""
      WITH source_statistics AS (
        SELECT
          source,
          COUNT(*) AS totalStories,

          SUM(CASE WHEN sourceCount > 1
            THEN 1 ELSE 0 END) AS sharedStories,

          SUM(CASE WHEN rank = 1
            THEN 1 ELSE 0 END) AS firstCount,

          SUM(CASE WHEN rank = 1 AND sourceCount > 1
            THEN 1 ELSE 0 END) AS sharedFirstCount,

          AVG(
            CASE WHEN sourceCount > 1
            THEN delayMinutes
            END
          ) AS averageDelayMinutes,

          MEDIAN(
            CASE WHEN sourceCount > 1
            THEN delayMinutes
            END
          ) AS medianDelayMinutes

        FROM story_results
        GROUP BY source
      )

      SELECT
        CASE
          WHEN sharedStories = 0 THEN NULL
          ELSE DENSE_RANK() OVER (
            ORDER BY averageDelayMinutes ASC NULLS LAST
          )
        END AS rank,

        source,
        totalStories,
        sharedStories,
        firstCount,
        sharedFirstCount,

        ROUND(averageDelayMinutes, 2)
          AS averageDelayMinutes,

        ROUND(medianDelayMinutes, 2)
          AS medianDelayMinutes,

        CASE
          WHEN sharedStories = 0 THEN NULL
          ELSE ROUND(
            sharedFirstCount * 100.0 / sharedStories, 2
          )
        END AS firstPercentage

      FROM source_statistics
      ORDER BY rank ASC NULLS LAST, source ASC
    """)
  }

  // 5. Delay distribution for shared stories only
  def delayDistribution(df: DataFrame): DataFrame = {

    prepareData(df).createOrReplaceTempView("story_results")

    df.sparkSession.sql("""
      SELECT
        source,
        COUNT(*) AS totalStories,

        SUM(CASE WHEN sourceCount > 1
          AND delayMinutes < 30
          THEN 1 ELSE 0 END) AS under30Min,

        SUM(CASE WHEN sourceCount > 1
          AND delayMinutes >= 30
          AND delayMinutes < 120
          THEN 1 ELSE 0 END) AS from30MinTo2Hours,

        SUM(CASE WHEN sourceCount > 1
          AND delayMinutes >= 120
          AND delayMinutes < 360
          THEN 1 ELSE 0 END) AS from2To6Hours,

        SUM(CASE WHEN sourceCount > 1
          AND delayMinutes >= 360
          AND delayMinutes < 1440
          THEN 1 ELSE 0 END) AS from6To24Hours,

        SUM(CASE WHEN sourceCount > 1
          AND delayMinutes >= 1440
          THEN 1 ELSE 0 END) AS over24Hours

      FROM story_results
      GROUP BY source
      ORDER BY source ASC
    """)
  }

  // 6. Head-to-head comparison
  def headToHead(df: DataFrame): DataFrame = {

    prepareData(df).createOrReplaceTempView("story_results")

    df.sparkSession.sql("""
      WITH comparisons AS (
        SELECT
          a.source AS sourceA,
          b.source AS sourceB,

          COUNT(*) AS sharedStories,

          SUM(CASE WHEN a.rank < b.rank
            THEN 1 ELSE 0 END) AS sourceAWins,

          SUM(CASE WHEN b.rank < a.rank
            THEN 1 ELSE 0 END) AS sourceBWins,

          SUM(CASE WHEN a.rank = b.rank
            THEN 1 ELSE 0 END) AS ties

        FROM story_results a

        INNER JOIN story_results b
          ON a.storyId = b.storyId
          AND a.sessionStart = b.sessionStart
          AND a.source < b.source

        GROUP BY a.source, b.source
      )

      SELECT *,
        ROUND(sourceAWins * 100.0 / sharedStories, 2)
          AS sourceAWinPercentage,

        ROUND(sourceBWins * 100.0 / sharedStories, 2)
          AS sourceBWinPercentage

      FROM comparisons
      ORDER BY sourceA, sourceB
    """)
  }

  // 7. Combine ranking and distribution
  def combinedStatistics(df: DataFrame): DataFrame = {

    val ranking = sourceRanking(df)

    val distribution = delayDistribution(df)
      .drop("totalStories")

    ranking.join(distribution, Seq("source"), "left")
      .orderBy(col("rank").asc_nulls_last, col("source"))
  }

  // 8. Save analytics results to MongoDB
  def saveToMongo(
                   df: DataFrame,
                   collection: String = "source_stats"
                 ): Unit = {

    df.write
      .format("mongodb")
      .option("connection.uri", mongoUri)
      .option("database", databaseName)
      .option("collection", collection)
      .mode("overwrite")
      .save()

    println(s"Saved results to $databaseName.$collection")
  }

  // 9. Run analytics
  def main(args: Array[String]): Unit = {

    val spark = SparkSession.builder()
      .appName("Source Analytics")
      .master("local[*]")
      .config("spark.sql.session.timeZone", "UTC")
      .config("spark.sql.shuffle.partitions", "4")
      .getOrCreate()

    spark.sparkContext.setLogLevel("WARN")

    try {

      val data = readFromMongo(spark).cache()

      try {

        if (data.isEmpty) {

          println("No source delays found in MongoDB.")

        } else {

          println("===== AVERAGE DELAY (SHARED STORIES) =====")
          averageDelay(data).show(false)

          println("===== FIRST PUBLISHER COUNT =====")
          firstPublisherCount(data).show(false)

          println("===== SOURCE STATISTICS =====")
          val statistics = combinedStatistics(data)
          statistics.show(false)

          println("===== HEAD-TO-HEAD =====")
          val comparisons = headToHead(data)
          comparisons.show(false)

          saveToMongo(statistics, "source_stats")
          saveToMongo(comparisons, "source_head_to_head")
        }

      } finally {
        data.unpersist()
      }

    } finally {
      spark.stop()
    }
  }
}