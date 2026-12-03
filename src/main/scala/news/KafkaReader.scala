package news

import org.apache.spark.sql.{DataFrame, SparkSession}
import org.apache.spark.sql.functions._
import org.apache.spark.sql.types._

object KafkaReader {

  // 1. Define article schema
  val articleSchema: StructType = new StructType()
    .add("articleId", StringType)
    .add("source", StringType)
    .add("title", StringType)
    .add("text", StringType)
    .add("url", StringType)
    .add("publishedAt", StringType)

  // 2. Read messages from Kafka
  def read(
            spark: SparkSession,
            bootstrapServers: String,
            topic: String,
            startingOffsets: String = "earliest"
          ): DataFrame = {

    val rawDF = spark.readStream
      .format("kafka")
      .option("kafka.bootstrap.servers", bootstrapServers)
      .option("subscribe", topic)
      .option("startingOffsets", startingOffsets)
      .load()

    parseArticles(rawDF)
  }

  // 3. Parse JSON messages
  def parseArticles(rawDF: DataFrame): DataFrame = {

    val articlesDF = rawDF
      .selectExpr("CAST(value AS STRING) AS json")
      .select(from_json(col("json"), articleSchema).as("data"))
      .select("data.*")

    validateArticles(articlesDF)
  }

  // 4. Convert timestamps and validate articles
  def validateArticles(df: DataFrame): DataFrame = {

    df.withColumn(
        "publishedAt",
        try_to_timestamp(col("publishedAt"))
      )
      .filter(
        col("articleId").isNotNull &&
          length(trim(col("articleId"))) > 0 &&
          col("source").isNotNull &&
          length(trim(col("source"))) > 0 &&
          col("title").isNotNull &&
          length(trim(col("title"))) > 0 &&
          col("text").isNotNull &&
          length(trim(col("text"))) > 0 &&
          col("url").isNotNull &&
          length(trim(col("url"))) > 0 &&
          col("publishedAt").isNotNull
      )
  }
}