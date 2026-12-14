package news.dashboard
import com.mongodb.client.{MongoClient, MongoClients, MongoDatabase}
import org.bson.Document
import org.bson.conversions.Bson
import com.mongodb.client.model.Filters
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date
import scala.jdk.CollectionConverters._

object DashboardRepository {

  private val mongoUri =
    sys.env.getOrElse("MONGODB_URI", "mongodb://localhost:27017")

  private val databaseName =
    sys.env.getOrElse("MONGODB_DATABASE", "news_tracker")

  private lazy val client: MongoClient =
    MongoClients.create(mongoUri)

  private lazy val database: MongoDatabase =
    client.getDatabase(databaseName)

  private def readCollection(
                              name: String,
                              filter: Bson = new Document()
                            ): String = {

    val cursor = database
      .getCollection(name)
      .find(filter)
      .projection(new Document("_id", 0))
      .iterator()

    try {
      cursor.asScala
        .map(_.toJson())
        .mkString("[", ",", "]")
    } finally {
      cursor.close()
    }
  }

  private def dateFilter(
                          field: String,
                          source: Option[String],
                          from: Option[String],
                          to: Option[String]
                        ): Bson = {

    val filters = Seq(
      source.filter(_.nonEmpty)
        .map(s => Filters.eq("source", s)),

      from.filter(_.nonEmpty).map { value =>
        val date = Date.from(
          LocalDate.parse(value)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant
        )

        Filters.gte(field, date)
      },

      to.filter(_.nonEmpty).map { value =>
        val date = Date.from(
          LocalDate.parse(value)
            .plusDays(1)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant
        )

        Filters.lt(field, date)
      }
    ).flatten

    if (filters.isEmpty) new Document()
    else Filters.and(filters.asJava)
  }

  def sourceStats(source: Option[String]): String = {

    val filter = source.filter(_.nonEmpty)
      .map(s => Filters.eq("source", s))
      .getOrElse(new Document())

    readCollection("source_stats", filter)
  }

  def sourceDelays(
                    source: Option[String],
                    from: Option[String],
                    to: Option[String]
                  ): String = {

    readCollection(
      "source_delays",
      dateFilter("publishedAt", source, from, to)
    )
  }

  def hourlyActivity(
                      source: Option[String],
                      from: Option[String],
                      to: Option[String]
                    ): String = {

    readCollection(
      "hourly_activity",
      dateFilter("windowStart", source, from, to)
    )
  }

  def headToHead(): String = {
    readCollection("source_head_to_head")
  }

  def health(): String = {

    database.runCommand(new Document("ping", 1))

    """{"status":"connected"}"""
  }

  def close(): Unit = {
    client.close()
  }
}
