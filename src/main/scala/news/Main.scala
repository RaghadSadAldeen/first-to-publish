package news

import org.apache.spark.sql.SparkSession

/**
 * Runs the streaming pipeline in one Spark application:
 * news-articles → StoryStream (Part 4) → news-with-story → DelayStream (Part 5).
 * Run: sbt "runMain news.Main [similarityThreshold]"
 */
object Main {

  def main(args: Array[String]): Unit = {
    val threshold = args.headOption.map(_.toDouble).getOrElse(0.25)

    val spark = SparkSession.builder()
      .appName("First-to-Publish")
      .master("local[*]")
      .config("spark.sql.session.timeZone", "UTC")
      .config("spark.sql.shuffle.partitions", "4")
      .getOrCreate()
    spark.sparkContext.setLogLevel("WARN")

    println(s"First-to-Publish pipeline started (similarity threshold $threshold)")
    StoryStream.start(spark, similarityThreshold = threshold)
    DelayStream.start(spark)
    spark.streams.awaitAnyTermination()
  }
}