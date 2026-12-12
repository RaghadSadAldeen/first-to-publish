package news

import org.apache.spark.sql.{DataFrame, SparkSession}
import org.apache.spark.sql.functions._
import org.apache.spark.sql.streaming.{StreamingQuery, Trigger}
import org.apache.spark.sql.types._

/**
 * Part 5 streaming job: reads articles that already carry a storyId from Kafka,
 * groups each story into an event-time session window with a watermark, and
 * writes each finished story's per-source delays.
 */
object DelayStream {

  val storyArticleSchema: StructType = new StructType()
    .add("storyId", StringType)
    .add("articleId", StringType)
    .add("source", StringType)
    .add("title", StringType)
    .add("url", StringType)
    .add("publishedAt", StringType)

  def readStoryArticles(
                         spark: SparkSession,
                         bootstrapServers: String,
                         topic: String,
                         startingOffsets: String = "earliest"
                       ): DataFrame =
    spark.readStream
      .format("kafka")
      .option("kafka.bootstrap.servers", bootstrapServers)
      .option("subscribe", topic)
      .option("startingOffsets", startingOffsets)
      .load()
      .selectExpr("CAST(value AS STRING) AS json")
      .select(from_json(col("json"), storyArticleSchema).as("a"))
      .select("a.*")
      .withColumn("publishedAt", try_to_timestamp(col("publishedAt")))
      .filter(col("storyId").isNotNull && col("source").isNotNull && col("publishedAt").isNotNull)


  /**
   * Saves one micro-batch of per-source delays.
   * Part 6 (MongoDB): replace the body with an upsert into the "source_delays"
   * collection, keyed on storyId + sessionStart + source.
   */
  def saveDelays(delays: DataFrame): Unit =
    delays.write.mode("append").json("output/source-delays")

  def start(
             spark: SparkSession,
             bootstrapServers: String = "localhost:9092",
             sessionGap: String = "24 hours",
             watermarkDelay: String = "2 hours"
           ): StreamingQuery = {
    val articles = readStoryArticles(spark, bootstrapServers, "news-with-story")
    val sessions = DelayCalculator.storySessions(articles, sessionGap, watermarkDelay)

    sessions.writeStream
      .queryName("delay-stream")
      .outputMode("append") // session windows emit each story once, when it is final
      .option("checkpointLocation", "checkpoints/delay-stream")
      .trigger(Trigger.ProcessingTime("5 seconds"))
      .foreachBatch { (batch: DataFrame, batchId: Long) =>
        val delays = DelayCalculator.sourceDelays(batch).cache()
        val rows = delays.count()
        if (rows > 0) {
          val stories = delays.select("storyId", "sessionStart").distinct().count()
          println(s"[delay-stream] batch $batchId: $stories finished stories, $rows source rows")
          delays
            .filter(col("sourceCount") > 1)
            .orderBy(col("sourceCount").desc, col("storyId"), col("rank"))
            .select("storyId", "source", "publishedAt", "firstSource", "delayMinutes", "rank", "sourceCount")
            .show(15, truncate = false)
          saveDelays(delays)
        }
        delays.unpersist()
        ()
      }
      .start()
  }
}