package news

import org.apache.spark.sql.SparkSession
import org.apache.spark.sql.expressions.Window
import org.apache.spark.sql.functions._

object DataPreparation {

  def main(args: Array[String]): Unit = {

    // Optional arguments: input file, output directory
    val inputPath = args.headOption.getOrElse(
      "data/raw/babel-briefings-v1-gb (1).json"
    )

    val outputPath = args.lift(1).getOrElse(
      "data/prepared/news_jan_mar_2021"
    )

    val spark = SparkSession.builder()
      .appName("Prepare News Dataset")
      .master("local[2]")
      .config("spark.sql.session.timeZone", "UTC")
      .getOrCreate()

    spark.sparkContext.setLogLevel("ERROR")

    try {

      // 1. Read the original JSON array.
      val rawNews = spark.read
        .option("multiLine", "true")
        .json(inputPath)

      // 2. Select English articles from nine national sources.
      val selectedNews = rawNews
        .filter(
          col("language") === "en" &&
            col("source-name").isin(
              "BBC News",
              "The Guardian",
              "Sky.com",
              "Daily Mail",
              "Mirror Online",
              "Express",
              "Telegraph.co.uk",
              "The Sun",
              "Independent"
            )
        )
        .withColumn(
          "publicationTime",
          try_to_timestamp(col("publishedAt"))
        )

      // 3. Select January–March 2021 in UTC and standardise the fields.
      val preparedNews = selectedNews
        .filter(
          col("publicationTime") >=
            lit("2021-01-01T00:00:00Z").cast("timestamp")
        )
        .filter(
          col("publicationTime") <
            lit("2021-04-01T00:00:00Z").cast("timestamp")
        )
        .select(
          concat(
            lit("babel-"),
            col("ID").cast("string")
          ).as("articleId"),

          trim(col("source-name")).as("source"),

          regexp_replace(
            trim(col("title")),
            "(?i)\\s+[-|–]\\s+(BBC News|BBC Sport|bbc\\.co\\.uk|The Guardian|MSN UK|Sky News|sky\\.com|Daily Mail|Mirror Online|Mirror\\.co\\.uk|Scottish Daily Record|Daily Express|Express|Telegraph\\.co\\.uk|The Telegraph|The Sun|The Independent)$",
            ""
          ).as("title"),
          trim(
            concat_ws(
              " ",
              col("description"),
              col("content")
            )
          ).as("text"),

          trim(col("url")).as("url"),

          date_format(
            col("publicationTime"),
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
          ).as("publishedAt")
        )
        .cache()

      val preparedCount = preparedNews.count()

      // 4. Exclude articles with missing required fields.
      val requiredColumns = Seq(
        "articleId",
        "source",
        "title",
        "text",
        "url",
        "publishedAt"
      )

      val completeNews = preparedNews.filter(
        requiredColumns.map { name =>
          col(name).isNotNull &&
            length(trim(col(name))) > 0
        }.reduce(_ && _)
      )

      val completeCount = completeNews.count()

      // 5. Keep the earliest complete observed version per URL.
      // The article ID breaks ties consistently.
      val earliestVersion = Window
        .partitionBy("url")
        .orderBy(
          try_to_timestamp(col("publishedAt")).asc_nulls_last,
          col("articleId").asc
        )

      val finalNews = completeNews
        .withColumn(
          "versionRank",
          row_number().over(earliestVersion)
        )
        .filter(col("versionRank") === 1)
        .drop("versionRank")
        .cache()

      val finalCount = finalNews.count()

      // 6. Validate the result before saving.
      require(
        finalCount > 0,
        "No valid articles to save."
      )

      require(
        finalNews.select("articleId").distinct().count() == finalCount,
        "Repeated article IDs found; review before saving."
      )

      require(
        finalNews.select("url").distinct().count() == finalCount,
        "Repeated URLs found; review before saving."
      )

      // 7. Save one JSON Lines data file in chronological order.
      // Overwrites only the prepared output directory.
      finalNews
        .coalesce(1)
        .sortWithinPartitions(
          try_to_timestamp(col("publishedAt")).asc,
          col("articleId").asc
        )
        .write
        .mode("overwrite")
        .json(outputPath)

      // 8. Print preparation results.
      println("Prepared articles: " + preparedCount)

      println(
        "Excluded incomplete articles: " +
          (preparedCount - completeCount)
      )

      println(
        "Repeated URL versions removed: " +
          (completeCount - finalCount)
      )

      println("Final articles: " + finalCount)
      println("Saved to: " + outputPath)

      println("Final source counts:")

      finalNews
        .groupBy("source")
        .count()
        .orderBy(desc("count"))
        .show(false)

      println("First five prepared articles:")

      finalNews
        .orderBy(
          try_to_timestamp(col("publishedAt")).asc,
          col("articleId").asc
        )
        .show(5, 70)

      finalNews.unpersist()
      preparedNews.unpersist()

    } finally {
      spark.stop()
    }
  }
}