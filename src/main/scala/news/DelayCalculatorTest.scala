package news

import java.sql.Timestamp
import org.apache.spark.sql.SparkSession

/**
 * Checks DelayCalculator on a small hand-made example where articles
 * arrive in a different order from their publication times.
 * Run: sbt "runMain news.DelayCalculatorTest"
 */
object DelayCalculatorTest {

  case class StoryArticle(
                           storyId: String, articleId: String, source: String,
                           title: String, url: String, publishedAt: Timestamp
                         )

  private def t(time: String): Timestamp = Timestamp.valueOf(s"2021-03-01 $time:00")

  def main(args: Array[String]): Unit = {
    val spark = SparkSession.builder()
      .appName("DelayCalculatorTest")
      .master("local[2]")
      .config("spark.sql.session.timeZone", "UTC")
      .getOrCreate()
    spark.sparkContext.setLogLevel("ERROR")
    import spark.implicits._

    try {
      // Arrival order differs from publication order: Sky arrives before BBC.
      val articles = Seq(
        StoryArticle("s1", "a2", "Sky.com",      "School opens", "u2", t("10:04")),
        StoryArticle("s1", "a1", "BBC News",     "School opens", "u1", t("10:00")),
        StoryArticle("s1", "a3", "The Guardian", "School opens", "u3", t("10:12")),
        StoryArticle("s1", "a4", "BBC News",     "School update", "u4", t("10:30")), // BBC follow-up: ignored
        StoryArticle("s2", "b1", "Daily Mail",   "Only one source", "u5", t("11:00"))
      ).toDF()

      // The same query also runs on a static DataFrame (withWatermark is a no-op here).
      val sessions = DelayCalculator.storySessions(articles)
      val result = DelayCalculator.sourceDelays(sessions).orderBy("storyId", "rank").cache()

      result.select("storyId", "source", "publishedAt", "firstSource", "delayMinutes", "rank", "sourceCount")
        .show(truncate = false)

      val s1 = result.filter($"storyId" === "s1")
        .select("source", "delayMinutes", "rank").as[(String, Double, Int)].collect()

      require(s1.toSeq == Seq(
        ("BBC News", 0.0, 1), ("Sky.com", 4.0, 2), ("The Guardian", 12.0, 3)
      ), s"Unexpected s1 result: ${s1.mkString(", ")}")

      require(result.filter($"storyId" === "s1").select("firstSource").as[String].collect().forall(_ == "BBC News"),
        "BBC News should be the first publisher of s1")

      val s2 = result.filter($"storyId" === "s2").select("delayMinutes", "sourceCount").as[(Double, Long)].collect()
      require(s2.toSeq == Seq((0.0, 1L)), s"Unexpected s2 result: ${s2.mkString(", ")}")

      println("ALL DELAY CALCULATOR TESTS PASSED")
    } finally {
      spark.stop()
    }
  }
}