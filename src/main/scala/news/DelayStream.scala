
package news

import org.apache.spark.sql.{DataFrame, SparkSession}
import org.apache.spark.sql.functions._
import org.apache.spark.sql.streaming.{StreamingQuery, Trigger}
import org.apache.spark.sql.types._

object DelayStream {

  // Schema for articles received from Kafka topic: news-with-story
  val storyArticleSchema: StructType = new StructType()
    .add("storyId", StringType)
    .add("articleId", StringType)
    .add("source", StringType)
    .add("title", StringType)
    .add("url", StringType)
    .add("publishedAt", StringType)

  // Read articles that already have storyId assigned by StoryStream
  def readStoryArticles(
                         spark: SparkSession,
                         bootstrapServers: String,
                         topic: String,
                         startingOffsets: String = "earliest"
                       ): DataFrame = {

    spark.readStream
      .format("kafka")
      .option("kafka.bootstrap.servers", bootstrapServers)
      .option("subscribe", topic)
      .option("startingOffsets", startingOffsets)
      .load()
      .selectExpr("CAST(value AS STRING) AS json")
      .select(from_json(col("json"), storyArticleSchema).as("article"))
      .select("article.*")
      .withColumn(
        "publishedAt",
        try_to_timestamp(col("publishedAt"))
      )
      .filter(
        col("storyId").isNotNull &&
          col("source").isNotNull &&
          col("publishedAt").isNotNull
      )
  }

  // Save source delays to MongoDB using idempotent upsert
  def saveDelays(delays: DataFrame): Unit = {
    MongoSink.saveDelays(delays)
  }

  def start( spark: SparkSession, bootstrapServers: String = "localhost:9092",sessionGap: String = "24 hours",watermarkDelay: String = "2 hours"
           ): StreamingQuery = {

    val articles = readStoryArticles( spark,bootstrapServers, "news-with-story" )

    val sessions =DelayCalculator.storySessions(articles,sessionGap,watermarkDelay)

    sessions.writeStream
      .queryName("delay-stream")
      .outputMode("append")
      .option(
        "checkpointLocation",
        "checkpoints/delay-stream"
      )
      .trigger(Trigger.ProcessingTime("5 seconds"))
      .foreachBatch { (batch: DataFrame, batchId: Long) =>
        val delays = DelayCalculator.sourceDelays(batch).cache()
        try {
          val rowCount = delays.count()

          if (rowCount > 0) {

            val storyCount =
              delays
                .select("storyId", "sessionStart")
                .distinct()
                .count()

            println(
              s"[delay-stream] Batch $batchId: " +
                s"$storyCount stories, $rowCount source records"
            )

            delays
              .filter(col("sourceCount") > 1)
              .orderBy(
                col("sourceCount").desc,
                col("storyId"),
                col("rank")
              )
              .select(
                "storyId",
                "source",
                "publishedAt",
                "firstSource",
                "delayMinutes",
                "rank",
                "sourceCount"
              )
              .show(15, truncate = false)
            saveDelays(delays)
          }

        } finally {
          delays.unpersist()
        }

        ()
      }
      .start()
  }

  // Save hourly activity to MongoDB using upsert
  def saveHourly(counts: DataFrame): Unit = {
    MongoSink.saveHourly(counts)
  }

  // Hourly activity stream
  def startHourly(
                   spark: SparkSession,
                   bootstrapServers: String = "localhost:9092",
                   watermarkDelay: String = "2 hours"
                 ): StreamingQuery = {

    val articles =
      KafkaReader.read(
        spark,
        bootstrapServers,
        "news-articles"
      )

    val counts =
      DelayCalculator.hourlyActivity(
        articles,
        watermarkDelay
      )

    counts.writeStream
      .queryName("hourly-activity")
      .outputMode("update")
      .option(
        "checkpointLocation",
        "checkpoints/hourly-activity"
      )
      .trigger(Trigger.ProcessingTime("5 seconds"))
      .foreachBatch { (batch: DataFrame, batchId: Long) =>

        if (!batch.isEmpty) {

          val rowCount = batch.count()

          println(
            s"[hourly-activity] Batch $batchId: " +
              s"$rowCount updated window/source records"
          )

          saveHourly(batch)
        }

        ()
      }
      .start()
  }
}
