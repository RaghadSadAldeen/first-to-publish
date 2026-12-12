
package news

import org.apache.spark.sql.{DataFrame, Row}

import com.mongodb.client.{MongoClient, MongoCollection, MongoDatabase}
import com.mongodb.client.model.{IndexOptions, UpdateOneModel, UpdateOptions, WriteModel, Indexes}
import com.mongodb.client.MongoClients

import org.bson.Document

import java.sql.Timestamp
import java.util.Date
import scala.collection.mutable.ArrayBuffer

object MongoSink {

  private val mongoUri = sys.env.getOrElse("MONGODB_URI", "mongodb://localhost:27017")
  private val databaseName = sys.env.getOrElse("MONGODB_DATABASE", "news_tracker")

  private lazy val client: MongoClient = MongoClients.create(mongoUri)
  private lazy val database: MongoDatabase = client.getDatabase(databaseName)
  private lazy val delaysCollection: MongoCollection[Document] = database.getCollection("source_delays")
  private lazy val hourlyCollection: MongoCollection[Document] = database.getCollection("hourly_activity")

  private val batchSize = 500

  private def ensureIndexes(): Unit = {
    delaysCollection.createIndex(
      Indexes.ascending("storyId", "sessionStart", "source"),
      new IndexOptions().unique(true)
    )

    hourlyCollection.createIndex(
      Indexes.ascending("windowStart", "source"),
      new IndexOptions().unique(true)
    )
  }

  private def convertValue(value: Any): AnyRef = {
    value match {
      case null => null
      case ts: Timestamp => new Date(ts.getTime)
      case date: java.sql.Date => new Date(date.getTime)
      case date: Date => date
      case other => other.asInstanceOf[AnyRef]
    }
  }

  private def rowToDocument(row: Row, columns: Seq[String]): Document = {
    val document = new Document()

    columns.zipWithIndex.foreach {
      case (columnName, index) =>
        document.append(columnName, convertValue(row.get(index)))
    }

    document
  }

  private def flush(collection: MongoCollection[Document], operations: ArrayBuffer[WriteModel[Document]]): Unit = {
    if (operations.nonEmpty) {
      val models = new java.util.ArrayList[WriteModel[Document]]()
      operations.foreach(models.add)

      collection.bulkWrite(models, new com.mongodb.client.model.BulkWriteOptions().ordered(false))
      operations.clear()
    }
  }

  private def upsertBatch(df: DataFrame, collection: MongoCollection[Document], keyFields: Seq[String]): Unit = {
    ensureIndexes()

    val columns = df.columns.toSeq
    val keyIndexes = keyFields.map(columns.indexOf)

    require(keyIndexes.forall(_ >= 0), s"Missing required key columns: ${keyFields.mkString(", ")}")

    val iterator = df.toLocalIterator()
    val operations = ArrayBuffer.empty[WriteModel[Document]]

    while (iterator.hasNext) {
      val row = iterator.next()

      require(
        keyIndexes.forall(index => !row.isNullAt(index)),
        s"Null value found in key fields: ${keyFields.mkString(", ")}"
      )

      val document = rowToDocument(row, columns)
      val filter = new Document()

      keyFields.zip(keyIndexes).foreach {
        case (field, index) =>
          filter.append(field, convertValue(row.get(index)))
      }

      val update = new Document("$set", document)

      operations += new UpdateOneModel[Document](
        filter,
        update,
        new UpdateOptions().upsert(true)
      )

      if (operations.size >= batchSize) {
        flush(collection, operations)
      }
    }

    flush(collection, operations)
  }

  def saveDelays(delays: DataFrame): Unit = {
    upsertBatch(delays, delaysCollection, Seq("storyId", "sessionStart", "source"))

    println(s"[MongoSink] Upserted source delays into $databaseName.source_delays")
  }

  def saveHourly(counts: DataFrame): Unit = {
    upsertBatch(counts, hourlyCollection, Seq("windowStart", "source"))

    println(s"[MongoSink] Upserted hourly activity into $databaseName.hourly_activity")
  }

  def close(): Unit = {
    client.close()
  }
}
