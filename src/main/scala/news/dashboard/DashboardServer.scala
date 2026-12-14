package news.dashboard
import com.sun.net.httpserver.{HttpServer, HttpExchange}
import java.net.{InetSocketAddress, URLDecoder}
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import org.bson.Document
import scala.util.control.NonFatal
object DashboardServer {

  private def send(
                    exchange: HttpExchange,
                    status: Int,
                    contentType: String,
                    body: Array[Byte]
                  ): Unit = {

    exchange.getResponseHeaders.set(
      "Content-Type",
      contentType
    )

    exchange.getResponseHeaders.set(
      "Cache-Control",
      "no-store"
    )

    exchange.sendResponseHeaders(status, body.length.toLong)

    val output = exchange.getResponseBody

    try {
      output.write(body)
    } finally {
      output.close()
    }
  }

  private def sendJson(
                        exchange: HttpExchange,
                        status: Int,
                        json: String
                      ): Unit = {

    send(
      exchange,
      status,
      "application/json; charset=UTF-8",
      json.getBytes(StandardCharsets.UTF_8)
    )
  }

  private def queryParams(
                           exchange: HttpExchange
                         ): Map[String, String] = {

    Option(exchange.getRequestURI.getRawQuery)
      .getOrElse("")
      .split("&")
      .filter(_.nonEmpty)
      .map { parameter =>

        val parts = parameter.split("=", 2)

        val key = URLDecoder.decode(
          parts(0),
          StandardCharsets.UTF_8
        )

        val value = URLDecoder.decode(
          if (parts.length > 1) parts(1) else "",
          StandardCharsets.UTF_8
        )

        key -> value
      }
      .toMap
  }

  private def handleApi(exchange: HttpExchange): Unit = {

    if (exchange.getRequestMethod != "GET") {
      sendJson(exchange, 405, """{"error":"Method not allowed"}""")
      return
    }

    try {

      val params = queryParams(exchange)

      val source = params.get("source")
      val from = params.get("from")
      val to = params.get("to")

      val result = exchange.getRequestURI.getPath match {

        case "/api/health" =>
          DashboardRepository.health()

        case "/api/source-stats" =>
          DashboardRepository.sourceStats(source)

        case "/api/source-delays" =>
          DashboardRepository.sourceDelays(source, from, to)

        case "/api/hourly-activity" =>
          DashboardRepository.hourlyActivity(source, from, to)

        case "/api/head-to-head" =>
          DashboardRepository.headToHead()

        case _ =>
          sendJson(exchange, 404, """{"error":"Endpoint not found"}""")
          return
      }

      sendJson(exchange, 200, result)

    } catch {

      case _: java.time.format.DateTimeParseException =>
        sendJson(
          exchange,
          400,
          """{"error":"Invalid date. Use YYYY-MM-DD"}"""
        )

      case NonFatal(error) =>

        System.err.println(
          s"[Dashboard] ${error.getMessage}"
        )

        sendJson(
          exchange,
          500,
          new Document(
            "error",
            "Unable to read dashboard data"
          ).toJson()
        )
    }
  }

  private def handleStatic(exchange: HttpExchange): Unit = {

    if (exchange.getRequestMethod != "GET") {
      sendJson(exchange, 405, """{"error":"Method not allowed"}""")
      return
    }

    val path = exchange.getRequestURI.getPath match {

      case "/" => "/index.html"
      case other => other
    }

    val allowedFiles = Set(
      "/index.html",
      "/style.css",
      "/dashboard.js",
      "/api.js",
      "/activity.html",
      "/activity.js"
    )

    if (!allowedFiles.contains(path)) {
      sendJson(exchange, 404, """{"error":"File not found"}""")
      return
    }

    val resource = getClass.getResourceAsStream(
      s"/dashboard$path"
    )

    if (resource == null) {

      sendJson(exchange, 404, """{"error":"File not found"}""")

    } else {

      val contentType =
        if (path.endsWith(".html"))
          "text/html; charset=UTF-8"
        else if (path.endsWith(".css"))
          "text/css; charset=UTF-8"
        else if (path.endsWith(".js"))
          "application/javascript; charset=UTF-8"
        else
          "application/octet-stream"

      try {
        send(
          exchange,
          200,
          contentType,
          resource.readAllBytes()
        )
      } finally {
        resource.close()
      }
    }
  }

  def main(args: Array[String]): Unit = {

    val port = sys.env
      .getOrElse("DASHBOARD_PORT", "8080")
      .toInt

    val server = HttpServer.create(
      new InetSocketAddress("127.0.0.1", port),
      0
    )

    val executor = Executors.newFixedThreadPool(4)

    server.createContext(
      "/api/",
      (exchange: HttpExchange) => handleApi(exchange)
    )

    server.createContext(
      "/",
      (exchange: HttpExchange) => handleStatic(exchange)
    )

    server.setExecutor(executor)

    sys.addShutdownHook {
      server.stop(0)
      executor.shutdown()
      DashboardRepository.close()
    }

    server.start()

    println("----------------------------------------")
    println("First-to-Publish Dashboard")
    println(s"URL: http://localhost:$port")
  }
}
