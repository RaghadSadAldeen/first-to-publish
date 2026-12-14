package news

import org.apache.spark.sql.{Row, SparkSession}
import java.sql.Timestamp

object SourceAnalyticsTest {

  def main(args: Array[String]): Unit = {

    val spark = SparkSession.builder()
      .appName("Source Analytics Test")
      .master("local[*]")
      .config("spark.sql.session.timeZone", "UTC")
      .config("spark.sql.shuffle.partitions", "4")
      .getOrCreate()

    spark.sparkContext.setLogLevel("WARN")

    import spark.implicits._

    val t1 = Timestamp.valueOf("2021-03-01 10:00:00")
    val t2 = Timestamp.valueOf("2021-03-02 10:00:00")

    val columns = Seq(
      "storyId",
      "sessionStart",
      "source",
      "delayMinutes",
      "rank",
      "sourceCount"
    )

    def number(row: Row, field: String): Double =
      row.getAs[java.lang.Number](field).doubleValue()

    def isNull(row: Row, field: String): Boolean =
      row.isNullAt(row.fieldIndex(field))

    val distributionFields = Seq(
      "under30Min",
      "from30MinTo2Hours",
      "from2To6Hours",
      "from6To24Hours",
      "over24Hours"
    )

    try {

      val mockData = Seq(
        ("S1", t1, "BBC News", 0.0, 1, 3L),
        ("S1", t1, "The Guardian", 4.0, 2, 3L),
        ("S1", t1, "Sky News", 12.0, 3, 3L),

        ("S2", t2, "BBC News", 2.0, 2, 3L),
        ("S2", t2, "The Guardian", 0.0, 1, 3L),
        ("S2", t2, "Sky News", 5.0, 3, 3L)

      ).toDF(columns: _*)

      println("===== MOCK DATA =====")
      mockData.show(false)

      // Test 1: Average delay
      val averages = SourceAnalytics.averageDelay(mockData)
        .collect()
        .map(r => r.getAs[String]("source") ->
          number(r, "averageDelayMinutes"))
        .toMap

      assert(averages.size == 3)
      assert(averages("BBC News") == 1.0)
      assert(averages("The Guardian") == 2.0)
      assert(averages("Sky News") == 8.5)

      println("Test 1: Average Delay Passed!")

      // Test 2: First publisher count
      val firstCounts =
        SourceAnalytics.firstPublisherCount(mockData)
          .collect()
          .map(r => r.getAs[String]("source") ->
            number(r, "firstCount"))
          .toMap

      assert(firstCounts.size == 3)
      assert(firstCounts("BBC News") == 1)
      assert(firstCounts("The Guardian") == 1)
      assert(firstCounts("Sky News") == 0)

      println("Test 2: First Publisher Count Passed!")

      val ranking = SourceAnalytics.sourceRanking(mockData)

      ranking.show(false)

      val rows = ranking.collect()
        .map(r => r.getAs[String]("source") -> r)
        .toMap

      // Test 3: Source ranking
      assert(number(rows("BBC News"), "rank") == 1)
      assert(number(rows("The Guardian"), "rank") == 2)
      assert(number(rows("Sky News"), "rank") == 3)

      println("Test 3: Source Ranking Passed!")

      // Test 4: Total stories
      assert(rows.values.forall(
        r => number(r, "totalStories") == 2
      ))

      println("Test 4: Total Stories Passed!")

      // Test 5: First percentage
      assert(number(rows("BBC News"), "firstPercentage") == 50)
      assert(number(rows("The Guardian"), "firstPercentage") == 50)
      assert(number(rows("Sky News"), "firstPercentage") == 0)

      println("Test 5: First Percentage Passed!")

      // Test 6: Duplicate records
      val duplicateData = mockData.union(mockData)

      assert(SourceAnalytics.prepareData(duplicateData).count() == 6)

      val duplicateRows =
        SourceAnalytics.sourceRanking(duplicateData)
          .collect()
          .map(r => r.getAs[String]("source") -> r)
          .toMap

      assert(number(duplicateRows("BBC News"), "firstCount") == 1)
      assert(number(duplicateRows("BBC News"), "totalStories") == 2)
      assert(number(duplicateRows("BBC News"), "averageDelayMinutes") == 1)

      println("Test 6: Duplicate Records Passed!")

      // Test 7: Ranking ties
      val tieData = Seq(
        ("S1", t1, "BBC News", 0.0, 1, 3L),
        ("S1", t1, "The Guardian", 0.0, 1, 3L),
        ("S1", t1, "Sky News", 5.0, 3, 3L)
      ).toDF(columns: _*)

      val tieRows = SourceAnalytics.sourceRanking(tieData)
        .collect()
        .map(r => r.getAs[String]("source") -> r)
        .toMap

      assert(number(tieRows("BBC News"), "rank") == 1)
      assert(number(tieRows("The Guardian"), "rank") == 1)
      assert(number(tieRows("Sky News"), "rank") == 2)

      assert(number(tieRows("BBC News"), "firstCount") == 1)
      assert(number(tieRows("The Guardian"), "firstCount") == 1)

      println("Test 7: Ranking Ties Passed!")

      // Test 8: Single-source story
      val singleData = Seq(
        ("S1", t1, "BBC News", 0.0, 1, 1L)
      ).toDF(columns: _*)

      val singleRow =
        SourceAnalytics.sourceRanking(singleData).first()

      assert(number(singleRow, "totalStories") == 1)
      assert(number(singleRow, "sharedStories") == 0)
      assert(number(singleRow, "firstCount") == 1)
      assert(number(singleRow, "sharedFirstCount") == 0)

      assert(isNull(singleRow, "firstPercentage"))
      assert(isNull(singleRow, "averageDelayMinutes"))
      assert(isNull(singleRow, "medianDelayMinutes"))
      assert(isNull(singleRow, "rank"))

      println("Test 8: Single Source Passed!")

      // Test 9: Empty data
      val empty = mockData.limit(0)

      assert(SourceAnalytics.averageDelay(empty).count() == 0)
      assert(SourceAnalytics.firstPublisherCount(empty).count() == 0)
      assert(SourceAnalytics.sourceRanking(empty).count() == 0)
      assert(SourceAnalytics.delayDistribution(empty).count() == 0)
      assert(SourceAnalytics.headToHead(empty).count() == 0)

      println("Test 9: Empty Data Passed!")

      // Test 10: Shared story percentage
      val sharedData = mockData.union(
        Seq(
          ("S3", t1, "BBC News", 0.0, 1, 1L)
        ).toDF(columns: _*)
      )

      val sharedRow =
        SourceAnalytics.sourceRanking(sharedData)
          .filter($"source" === "BBC News")
          .first()

      assert(number(sharedRow, "totalStories") == 3)
      assert(number(sharedRow, "sharedStories") == 2)
      assert(number(sharedRow, "firstCount") == 2)
      assert(number(sharedRow, "sharedFirstCount") == 1)
      assert(number(sharedRow, "firstPercentage") == 50)

      println("Test 10: Shared Percentage Passed!")

      // Test 11: Median delay
      val medianData = Seq(
        ("S1", t1, "BBC News", 10.0, 2, 2L),
        ("S2", t1, "BBC News", 20.0, 2, 2L),
        ("S3", t1, "BBC News", 30.0, 2, 2L),
        ("S4", t1, "BBC News", 40.0, 2, 2L),
        ("S5", t1, "BBC News", 10000.0, 2, 2L)
      ).toDF(columns: _*)

      val medianRow =
        SourceAnalytics.sourceRanking(medianData).first()

      assert(number(medianRow, "averageDelayMinutes") == 2020)
      assert(number(medianRow, "medianDelayMinutes") == 30)

      println("Test 11: Median Delay Passed!")

      // Test 12: Delay distribution
      val distributionData = Seq(
        ("S1", t1, "BBC News", 0.0, 1, 2L),
        ("S2", t1, "BBC News", 10.0, 2, 2L),
        ("S3", t1, "BBC News", 60.0, 2, 2L),
        ("S4", t1, "BBC News", 180.0, 2, 2L),
        ("S5", t1, "BBC News", 720.0, 2, 2L),
        ("S6", t1, "BBC News", 1500.0, 2, 2L)
      ).toDF(columns: _*)

      val distributionRow =
        SourceAnalytics.delayDistribution(distributionData).first()

      assert(number(distributionRow, "totalStories") == 6)
      assert(number(distributionRow, "under30Min") == 2)
      assert(number(distributionRow, "from30MinTo2Hours") == 1)
      assert(number(distributionRow, "from2To6Hours") == 1)
      assert(number(distributionRow, "from6To24Hours") == 1)
      assert(number(distributionRow, "over24Hours") == 1)

      println("Test 12: Delay Distribution Passed!")

      // Test 13: Distribution boundary values
      val boundaryData = Seq(
        0.0, 29.99,
        30.0, 119.99,
        120.0, 359.99,
        360.0, 1439.99,
        1440.0, 2000.0,
        -10.0
      ).zipWithIndex.map {
        case (delay, index) =>
          (s"S$index", t1, "BBC News", delay, 2, 2L)
      }.toDF(columns: _*)

      val boundaryRow =
        SourceAnalytics.delayDistribution(boundaryData).first()

      assert(number(boundaryRow, "totalStories") == 10)

      distributionFields.foreach { field =>
        assert(number(boundaryRow, field) == 2)
      }

      println("Test 13: Distribution Boundaries Passed!")

      // Test 14: Different sessions of the same story
      val sessionData = Seq(
        ("S1", t1, "BBC News", 0.0, 1, 2L),
        ("S1", t2, "BBC News", 10.0, 2, 2L)
      ).toDF(columns: _*)

      val sessionRow =
        SourceAnalytics.sourceRanking(sessionData).first()

      assert(number(sessionRow, "totalStories") == 2)
      assert(number(sessionRow, "averageDelayMinutes") == 5)
      assert(number(sessionRow, "firstCount") == 1)

      println("Test 14: Story Sessions Passed!")

      // Test 15: Head-to-head comparison
      val comparisons = SourceAnalytics.headToHead(mockData)

      comparisons.show(false)

      assert(comparisons.count() == 3)

      val bbcGuardian = comparisons.filter(
        $"sourceA" === "BBC News" &&
          $"sourceB" === "The Guardian"
      ).first()

      assert(number(bbcGuardian, "sharedStories") == 2)
      assert(number(bbcGuardian, "sourceAWins") == 1)
      assert(number(bbcGuardian, "sourceBWins") == 1)
      assert(number(bbcGuardian, "ties") == 0)
      assert(number(bbcGuardian, "sourceAWinPercentage") == 50)

      val bbcSky = comparisons.filter(
        $"sourceA" === "BBC News" &&
          $"sourceB" === "Sky News"
      ).first()

      assert(number(bbcSky, "sourceAWins") == 2)
      assert(number(bbcSky, "sourceBWins") == 0)

      println("Test 15: Head-to-Head Passed!")

      // Test 16: Head-to-head ties
      val tieComparison =
        SourceAnalytics.headToHead(tieData)
          .filter(
            $"sourceA" === "BBC News" &&
              $"sourceB" === "The Guardian"
          ).first()

      assert(number(tieComparison, "ties") == 1)
      assert(number(tieComparison, "sourceAWins") == 0)
      assert(number(tieComparison, "sourceBWins") == 0)

      println("Test 16: Head-to-Head Ties Passed!")

      // Test 17: Combined statistics
      val combined =
        SourceAnalytics.combinedStatistics(mockData)

      assert(combined.count() == 3)

      assert(combined.columns.contains("firstPercentage"))
      assert(combined.columns.contains("medianDelayMinutes"))
      assert(combined.columns.contains("under30Min"))

      combined.show(false)

      println("Test 17: Combined Statistics Passed!")

      // ==========================================
      // New tests for shared-story-only analytics
      // ==========================================

      val mixedData = Seq(
        ("S1", t1, "BBC News", 20.0, 2, 2L),
        ("S1", t1, "The Guardian", 0.0, 1, 2L),

        ("S2", t2, "BBC News", 100.0, 2, 2L),
        ("S2", t2, "The Guardian", 0.0, 1, 2L),

        ("S3", t1, "BBC News", 0.0, 1, 1L),
        ("S4", t1, "BBC News", 0.0, 1, 1L),
        ("S5", t1, "BBC News", 0.0, 1, 1L),

        ("S6", t1, "Sky News", 0.0, 1, 1L)

      ).toDF(columns: _*)

      println("===== MIXED SHARED AND INDIVIDUAL STORIES =====")
      mixedData.show(false)

      val mixedRanking =
        SourceAnalytics.sourceRanking(mixedData)

      val mixedRows = mixedRanking.collect()
        .map(r => r.getAs[String]("source") -> r)
        .toMap

      // Test 18: Average excludes individual stories
      val mixedAverage =
        SourceAnalytics.averageDelay(mixedData)
          .filter($"source" === "BBC News")
          .first()

      assert(number(mixedAverage, "averageDelayMinutes") == 60)

      assert(
        number(mixedRows("BBC News"), "averageDelayMinutes") == 60
      )

      assert(number(mixedRows("BBC News"), "totalStories") == 5)
      assert(number(mixedRows("BBC News"), "sharedStories") == 2)

      println("Test 18: Shared Average Delay Passed!")

      // Test 19: Median excludes individual stories
      assert(
        number(mixedRows("BBC News"), "medianDelayMinutes") == 60
      )

      println("Test 19: Shared Median Delay Passed!")

      // Test 20: Ranking unaffected by individual stories
      val rankingData = Seq(
        ("R1", t1, "BBC News", 20.0, 2, 2L),
        ("R1", t1, "The Guardian", 0.0, 1, 2L),

        ("R2", t2, "BBC News", 0.0, 1, 2L),
        ("R2", t2, "The Guardian", 10.0, 2, 2L),

        ("R3", t1, "BBC News", 0.0, 1, 1L),
        ("R4", t1, "BBC News", 0.0, 1, 1L),
        ("R5", t1, "BBC News", 0.0, 1, 1L)

      ).toDF(columns: _*)

      val correctedRanking =
        SourceAnalytics.sourceRanking(rankingData)
          .collect()
          .map(r => r.getAs[String]("source") -> r)
          .toMap

      assert(
        number(correctedRanking("BBC News"), "averageDelayMinutes") == 10
      )

      assert(
        number(correctedRanking("The Guardian"), "averageDelayMinutes") == 5
      )

      assert(number(correctedRanking("The Guardian"), "rank") == 1)
      assert(number(correctedRanking("BBC News"), "rank") == 2)

      println("Test 20: Unbiased Source Ranking Passed!")

      // Test 21: Distribution excludes individual stories
      val mixedDistribution =
        SourceAnalytics.delayDistribution(mixedData)
          .filter($"source" === "BBC News")
          .first()

      assert(number(mixedDistribution, "totalStories") == 5)
      assert(number(mixedDistribution, "under30Min") == 1)
      assert(number(mixedDistribution, "from30MinTo2Hours") == 1)
      assert(number(mixedDistribution, "from2To6Hours") == 0)
      assert(number(mixedDistribution, "from6To24Hours") == 0)
      assert(number(mixedDistribution, "over24Hours") == 0)

      println("Test 21: Shared Delay Distribution Passed!")

      // Test 22: Source with no shared stories
      val skyRow = mixedRows("Sky News")

      assert(number(skyRow, "totalStories") == 1)
      assert(number(skyRow, "sharedStories") == 0)
      assert(number(skyRow, "firstCount") == 1)
      assert(number(skyRow, "sharedFirstCount") == 0)

      assert(isNull(skyRow, "averageDelayMinutes"))
      assert(isNull(skyRow, "medianDelayMinutes"))
      assert(isNull(skyRow, "firstPercentage"))
      assert(isNull(skyRow, "rank"))

      val skyAverage =
        SourceAnalytics.averageDelay(mixedData)
          .filter($"source" === "Sky News")
          .first()

      assert(isNull(skyAverage, "averageDelayMinutes"))

      val skyDistribution =
        SourceAnalytics.delayDistribution(mixedData)
          .filter($"source" === "Sky News")
          .first()

      distributionFields.foreach { field =>
        assert(number(skyDistribution, field) == 0)
      }

      assert(
        mixedRanking.collect().last.getAs[String]("source") == "Sky News"
      )

      println("Test 22: No Shared Stories Passed!")

      // Test 23: Distribution sum equals shared stories
      val finalStatistics =
        SourceAnalytics.combinedStatistics(mixedData)

      val finalRows = finalStatistics.collect()

      assert(finalRows.length == 3)

      finalRows.foreach { row =>

        val distributionSum = distributionFields
          .map(field => number(row, field))
          .sum

        assert(
          distributionSum == number(row, "sharedStories"),
          s"Distribution mismatch for ${row.getAs[String]("source")}"
        )
      }

      assert(
        finalRows.last.getAs[String]("source") == "Sky News"
      )

      println("===== CORRECTED SOURCE STATISTICS =====")
      finalStatistics.show(false)

      println("Test 23: Distribution Consistency Passed!")

      println("========================================")
      println("All 23 Source Analytics Tests Passed!")
      println("========================================")

    } finally {
      spark.stop()
    }
  }
}