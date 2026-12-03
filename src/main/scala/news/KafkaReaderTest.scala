package news

import org.apache.spark.sql.{DataFrame, SparkSession}

object KafkaReaderTest {

  def main(args: Array[String]): Unit = {

    val spark = SparkSession.builder()
      .appName("KafkaReaderTest")
      .master("local[*]")
      .config("spark.sql.session.timeZone", "UTC")
      .getOrCreate()

    spark.sparkContext.setLogLevel("WARN")

    val articles = KafkaReader.read(
      spark,
      "localhost:9092",
      "news-articles",
      "earliest"
    )

    articles.printSchema()

    var totalReceived = 0L

    val query = articles.writeStream
      .outputMode("append")
      .foreachBatch { (batchDF: DataFrame, batchId: Long) =>

        val batchCount = batchDF.count()
        val uniqueCount = batchDF
          .select("articleId")
          .distinct()
          .count()

        println(s"Unique articles: $uniqueCount")
        println(s"Duplicate articles: ${batchCount - uniqueCount}")
        totalReceived += batchCount

        println(s"Batch ID: $batchId")
        println(s"Articles in batch: $batchCount")
        println(s"Total valid articles: $totalReceived")

      }
      .start()

    query.awaitTermination()
  }
}