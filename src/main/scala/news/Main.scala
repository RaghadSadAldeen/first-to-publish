package news

import org.apache.spark.sql.SparkSession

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

    try {
      println(s"First-to-Publish pipeline started (similarity threshold $threshold)")
      StoryStream.start(spark, similarityThreshold = threshold)
      DelayStream.start(spark)
      DelayStream.startHourly(spark)
      spark.streams.awaitAnyTermination()

    } finally {
      spark.streams.active.foreach(_.stop())
      MongoSink.close()
      spark.stop()
    }
  }
}