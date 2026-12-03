package news

import org.apache.spark.sql.SparkSession

object  KafkaReaderLocalTest {

  def main(args: Array[String]): Unit = {

    val spark = SparkSession.builder()
      .appName("NewsSpeedTracker")
      .master("local[*]")
      .config("spark.sql.session.timeZone", "UTC")
      .getOrCreate()

    spark.sparkContext.setLogLevel("WARN")

    import spark.implicits._

    // ==========================================
    // Test 1: Read and validate real articles
    // ==========================================

    println("===== Test 1: Real Articles =====")

    val rawDF = spark.read
      .text("data/prepared/news_march_2021")

    val articles = KafkaReader.parseArticles(rawDF)

    println("Original articles: " + rawDF.count())

    println("Valid articles: " + articles.count())

    println("Rejected articles: " +
      (rawDF.count() - articles.count()))

    articles.printSchema()

    articles.select(
      "articleId",
      "source",
      "title",
      "publishedAt"
    ).show(10, false)

    // ==========================================
    // Test 2: Validate incorrect articles
    // ==========================================

    println("===== Test 2: Validation =====")

    val invalidData = Seq(

      // Invalid publication date
      """{"articleId":"test1","source":"BBC","title":"Test","text":"News","url":"https://example.com","publishedAt":"wrong-date"}""",

      // Empty source
      """{"articleId":"test2","source":"","title":"Test","text":"News","url":"https://example.com","publishedAt":"2021-03-01T00:01:00Z"}""",

      // Valid article
      """{"articleId":"test3","source":"BBC","title":"Test","text":"News","url":"https://example.com","publishedAt":"2021-03-01T00:01:00Z"}"""

    ).toDF("value")

    val validated = KafkaReader.parseArticles(invalidData)

    println("Test articles: " + invalidData.count())

    println("Valid test articles: " + validated.count())

    println("Rejected test articles: " +
      (invalidData.count() - validated.count()))

    validated.show(false)

    // Verify validation results
    assert(validated.count() == 1,
      "Validation failed: expected one valid article")

    assert(validated.filter($"articleId" === "test3").count() == 1,
      "Validation failed: incorrect article accepted")

    println("Validation test passed successfully!")

    spark.stop()
  }
}