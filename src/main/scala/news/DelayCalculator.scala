package news

import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.expressions.Window
import org.apache.spark.sql.functions._

object DelayCalculator {

  // Farah's pause between two Kafka messages (replay speed), not a publication delay.
  def calculateDelay(delayMillis: Long): Long = delayMillis

  /**
   * Stateful streaming step: groups the articles of each story into an
   * event-time session window. The session grows while articles about the
   * story keep arriving within `sessionGap`; the watermark lets Spark drop
   * the state once the session can no longer change.
   */
  def storySessions(
                     articles: DataFrame,
                     sessionGap: String = "24 hours",
                     watermarkDelay: String = "2 hours"
                   ): DataFrame =
    articles
      .withWatermark("publishedAt", watermarkDelay)
      .groupBy(
        col("storyId"),
        session_window(col("publishedAt"), sessionGap).as("session")
      )
      .agg(
        min("publishedAt").as("firstPublishedAt"),
        count(lit(1)).as("articleCount"),
        collect_list(
          struct(col("publishedAt"), col("source"), col("articleId"), col("title"), col("url"))
        ).as("articles")
      )

  /**
   * Per-source result for finished story sessions (runs on each micro-batch).
   * Each source contributes its earliest article in the session.
   */
  def sourceDelays(sessions: DataFrame): DataFrame = {
    val articles = sessions
      .select(
        col("storyId"),
        col("session.start").as("sessionStart"),
        col("session.end").as("sessionEnd"),
        col("firstPublishedAt"),
        explode(col("articles")).as("a")
      )
      .select(col("storyId"), col("sessionStart"), col("sessionEnd"), col("firstPublishedAt"), col("a.*"))

    val perSource = Window
      .partitionBy("storyId", "sessionStart", "source")
      .orderBy(col("publishedAt"), col("articleId"))

    val earliestPerSource = articles
      .withColumn("n", row_number().over(perSource))
      .filter(col("n") === 1)
      .drop("n")

    val story = Window.partitionBy("storyId", "sessionStart")
    val byTime = story.orderBy(col("publishedAt"), col("source"))

    earliestPerSource
      .withColumn(
        "delayMinutes",
        (col("publishedAt").cast("long") - col("firstPublishedAt").cast("long")) / 60.0
      )
      .withColumn("rank", rank().over(story.orderBy(col("publishedAt"))))
      .withColumn("firstSource", first(col("source")).over(byTime))
      .withColumn("sourceCount", count(lit(1)).over(story))
      .select(
        "storyId", "sessionStart", "sessionEnd", "source", "articleId", "title", "url",
        "publishedAt", "firstPublishedAt", "firstSource", "delayMinutes", "rank", "sourceCount"
      )
  }


  /**
   * Counts how many articles each source published in each one-hour window of
   * event time. Late articles are accepted until the watermark passes the window.
   */
  def hourlyActivity(articles: DataFrame, watermarkDelay: String = "2 hours"): DataFrame =
    articles
      .withWatermark("publishedAt", watermarkDelay)
      .groupBy(window(col("publishedAt"), "1 hour").as("window"), col("source"))
      .agg(count(lit(1)).as("articleCount"))
      .select(
        col("window.start").as("windowStart"),
        col("window.end").as("windowEnd"),
        col("source"),
        col("articleCount")
      )
}