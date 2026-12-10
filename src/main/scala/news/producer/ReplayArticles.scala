
package news.producer

import java.util.Properties
import java.util.concurrent.atomic.AtomicLong

import org.apache.kafka.clients.producer.{Callback, KafkaProducer, ProducerRecord, RecordMetadata}
import org.apache.spark.sql.SparkSession

import news.DelayCalculator

object ReplayArticles {

  def main(args: Array[String]): Unit = {
    val delayMillis = args.headOption match {
      case Some(value) =>
        value.toLongOption.filter(_ > 0).getOrElse(
          throw new IllegalArgumentException(
            "Delay must be a positive number in milliseconds"
          )
        )
      case None => 1000L
    }
    val topic = "news-articles"
    val inputPath = "data/prepared/news_jan_mar_2021"
    
    val sentCount = new AtomicLong(0)
    val failedCount = new AtomicLong(0)
    val totalLatency = new AtomicLong(0)

    var spark: SparkSession = null
    var producer: KafkaProducer[String, String] = null
    val programStartTime = System.nanoTime()
    var replayStartTime = 0L
    var replayDurationNanos = 0L

    try {
      spark = SparkSession.builder()
        .appName("News Replay Producer")
        .master("local[2]")
        .getOrCreate()
      spark.sparkContext.setLogLevel("WARN")
      val articles = spark.read.json(inputPath)

      require(articles.columns.contains("articleId"), "articleId column is missing")
      require(articles.take(1).nonEmpty, "No articles found in input dataset")
      val properties = new Properties()
      properties.put("bootstrap.servers", "localhost:9092")
      properties.put("key.serializer", "org.apache.kafka.common.serialization.StringSerializer")
      properties.put("value.serializer", "org.apache.kafka.common.serialization.StringSerializer")
      properties.put("acks", "all")
      properties.put("enable.idempotence", "true")
      properties.put("retries", Integer.toString(Int.MaxValue))
      properties.put("max.in.flight.requests.per.connection", "5")

      producer = new KafkaProducer[String, String](properties)
      println(s"Starting replay to topic: $topic")
      println(s"Replay delay: $delayMillis ms")
      val messages = articles.selectExpr(
        "CAST(articleId AS STRING) AS articleId",
        "to_json(struct(*)) AS message"
      ).toLocalIterator()
      replayStartTime = System.nanoTime()
      while (messages.hasNext) {
        val row = messages.next()
        val articleId = row.getAs[String]("articleId")
        val message = row.getAs[String]("message")

        require(articleId != null && articleId.trim.nonEmpty, "Article has an invalid articleId")
        require(message != null && message.nonEmpty, s"Empty message for article $articleId")

        val sendStart = System.nanoTime()
        val record = new ProducerRecord[String, String](topic, articleId, message)

        try {
          producer.send(
            record,
            new Callback {
              override def onCompletion(metadata: RecordMetadata, exception: Exception): Unit = {
                if (exception == null) {
                  sentCount.incrementAndGet()
                  totalLatency.addAndGet(System.nanoTime() - sendStart)
                } else {
                  failedCount.incrementAndGet()
                  System.err.println(s"Failed to send article $articleId: ${exception.getMessage}")
                }
              }
            }
          )
        } catch {
          case e: Exception =>
            failedCount.incrementAndGet()
            throw e
        }
        if (messages.hasNext) {
          val delay = DelayCalculator.calculateDelay(delayMillis)
          Thread.sleep(delay)
        }
      }
      producer.flush()
      replayDurationNanos = System.nanoTime() - replayStartTime
      if (failedCount.get() > 0) {
        throw new RuntimeException(s"${failedCount.get()} Kafka messages failed")
      }
      println("Replay completed successfully!")
    } catch {
      case e: InterruptedException =>
        Thread.currentThread().interrupt()
        System.err.println("Replay interrupted")
        throw e
      case e: Exception =>
        System.err.println(s"Replay error: ${e.getMessage}")
        throw e
    } finally {
      try {
        if (producer != null) {
          producer.close()
        }
      } finally {
        try {
          if (spark != null) {
            spark.stop()
          }
        } finally {
          if (replayStartTime > 0 && replayDurationNanos == 0) {
            replayDurationNanos = System.nanoTime() - replayStartTime
          }

          val programSeconds = (System.nanoTime() - programStartTime) / 1e9
          val replaySeconds = replayDurationNanos / 1e9
          val successful = sentCount.get()
          val failed = failedCount.get()

          val throughput = if (replaySeconds > 0) successful / replaySeconds else 0.0

          val averageLatency = if (successful > 0) {
            totalLatency.get().toDouble / successful / 1e6
          } else {
            0.0
          }

          println("\n========== Replay Summary ==========")
          println(s"Successful messages: $successful")
          println(s"Failed messages    : $failed")
          println(f"Program time       : $programSeconds%.2f seconds")
          println(f"Replay time        : $replaySeconds%.2f seconds")
          println(f"Throughput         : $throughput%.2f messages/sec")
          println(f"Average latency    : $averageLatency%.2f ms")
        }
      }
    }
  }
}
