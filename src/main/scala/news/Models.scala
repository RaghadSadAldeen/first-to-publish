package news

import java.sql.Timestamp

case class Article(
                    articleId: String,
                    source: String,
                    title: String,
                    text: String,
                    url: String,
                    publishedAt: Timestamp
                  )