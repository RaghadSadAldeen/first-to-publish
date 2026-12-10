package news

import org.apache.spark.sql.{DataFrame, SparkSession}
import org.apache.spark.sql.functions._
import org.apache.spark.sql.streaming.{StreamingQuery, Trigger}

/**
 * Glue between Part 4 and Part 5: reads validated articles from Kafka,
 * assigns a storyId with StoryMatcher on every micro-batch, and publishes
 * the matched articles to the news-with-story topic.
 */
object StoryStream {

  def start(
             spark: SparkSession,
             bootstrapServers: String = "localhost:9092",
             similarityThreshold: Double = 0.40,
             triggerSeconds: Int = 30
           ): StreamingQuery = {
    val articles = KafkaReader.read(spark, bootstrapServers, "news-articles")

    // Articles already assigned to stories; new articles are compared with them.
    var previous: DataFrame = null
    var published = 0L

    articles.writeStream
      .queryName("story-stream")
      .option("checkpointLocation", "checkpoints/story-stream")
      .trigger(Trigger.ProcessingTime(s"$triggerSeconds seconds"))
      .foreachBatch { (batch: DataFrame, batchId: Long) =>
        // StoryMatcher reads publishedAt as ISO text, as in the prepared files.
        val incoming = batch.withColumn(
          "publishedAt", date_format(col("publishedAt"), "yyyy-MM-dd'T'HH:mm:ss'Z'"))
        if (previous == null) previous = StoryMatcher.emptyPreviousArticles(incoming).localCheckpoint()

        val result = StoryMatcher.matchBatch(incoming, previous, similarityThreshold = similarityThreshold)
        val matched = result.articles.cache()
        val count = matched.count()

        if (count > 0) {
          matched
            .select(
              col("storyId").as("key"),
              to_json(struct("storyId", "articleId", "source", "title", "url", "publishedAt")).as("value"))
            .write
            .format("kafka")
            .option("kafka.bootstrap.servers", bootstrapServers)
            .option("topic", "news-with-story")
            .save()
          published += count
          // Materialise the story state so its lineage does not grow with every batch.
          previous = result.allArticles.localCheckpoint()
        }
        matched.unpersist()
        println(s"[story-stream] batch $batchId: $count articles published to news-with-story (total $published)")
        ()
      }
      .start()
  }
}