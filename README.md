# First-to-Publish

**A real-time news source speed tracker.** Big Data Engineering (10672333), An-Najah National University.

The system replays historical news articles through Apache Kafka. Spark Structured Streaming groups articles about the same event into stories, finds which source published each story first, and measures how long the other sources took. Results are stored in MongoDB, summarised with Spark SQL, and shown on a live web dashboard.

![System architecture](docs/architecture.png)

## Results at a glance

| Metric | Value |
|---|---|
| Articles replayed | 9,885 from nine UK news sources (January–March 2021) |
| Completed story sessions | 9,561 |
| Stories covered by more than one source | 116 |
| Most often first on a shared story | Daily Mail (32 times, 59% of its shared stories) |
| Lowest average delay on shared stories | BBC News (141 minutes) |
| Busiest publication hour | 22:00 UTC |

## Team

| Member | Parts |
|---|---|
| Raghad Saad Al-Deen | 1. Dataset preparation · 5. Streaming windows, watermark and delays · Hourly Activity page |
| Farah Shaheen | 2. Kafka producer and replay · 6. MongoDB storage, upserts and indexes |
| Wijdan Dela | 3. Kafka ingestion and validation · 7. Spark SQL analytics and tests |
| Lujain Mohtaseb | 4. MinHash LSH story matching and evaluation · 8. Dashboard |

## How it works

| Stage | Component | What it does |
|---|---|---|
| 1 | `DataPreparation` | Selects nine UK national sources from the Babel Briefings dataset, standardises the fields, removes incomplete records and repeated URLs, and writes one JSON Lines file sorted by publication time. |
| 2 | `producer/ReplayArticles` | Sends the articles to the Kafka topic `news-articles` in publication order, with a configurable delay. |
| 3 | `KafkaReader` | Parses each Kafka record with an explicit schema and rejects records with missing fields or invalid timestamps. |
| 4 | `StoryMatcher`, `StoryStream` | MinHash LSH (5 hash tables) proposes candidate pairs; exact Jaccard similarity ≥ 0.25 within 48 hours confirms them; union-find assigns a `storyId`. Results go to the topic `news-with-story`. |
| 5 | `DelayCalculator`, `DelayStream` | Event-time session window per story (24-hour gap, 2-hour watermark, append mode): first publisher, rank and delay per source. A second query counts articles per source in 1-hour tumbling windows (update mode). |
| 6 | `MongoSink` | Bulk upserts into MongoDB on unique keys, so replays never create duplicates. |
| 7 | `SourceAnalytics` | Spark SQL batch job: rankings, average and median delays, delay distribution and head-to-head comparisons, calculated on shared stories only. |
| 8 | `dashboard/` | Scala HTTP server with JSON endpoints, and HTML, JavaScript and Chart.js pages that refresh every 10 seconds. |

`news.Main` runs the three streaming queries (stages 3–6) in one Spark application. `SourceAnalytics` runs separately as a batch job.

## Requirements

- Java 21
- sbt 1.11 (downloads Scala 2.13.16 and Spark 4.0.1)
- Apache Kafka 4.x in KRaft mode, at `localhost:9092` (the commands below assume `C:\kafka`)
- MongoDB at `localhost:27017`
- A browser with internet access (Chart.js loads from a CDN)

The prepared dataset is included in `data/prepared/news_jan_mar_2021/`.

## How to run

Run each long-running step in its own PowerShell terminal, from the project folder.

**1. Start Kafka.** On Windows, Kafka must start with an English locale, otherwise it writes file names with non-ASCII digits and fails.

```powershell
$env:KAFKA_OPTS="-Duser.language=en -Duser.country=US"
C:\kafka\bin\windows\kafka-server-start.bat C:\kafka\config\server.properties
```

First time only, create the two topics:

```powershell
C:\kafka\bin\windows\kafka-topics.bat --create --topic news-articles --bootstrap-server localhost:9092 --partitions 1 --replication-factor 1
C:\kafka\bin\windows\kafka-topics.bat --create --topic news-with-story --bootstrap-server localhost:9092 --partitions 1 --replication-factor 1
```

**2. Start MongoDB.** The database `news_tracker`, its collections and indexes are created automatically.

**3. Start the streaming pipeline.**

```powershell
sbt "runMain news.Main"
```

An optional argument sets the similarity threshold (default `0.25`).

**4. Replay the articles** (in a new terminal, while step 3 is running):

```powershell
sbt "runMain news.producer.ReplayArticles 10"
```

The argument is the pause between messages in milliseconds (default 1000). With `10`, all 9,885 articles are sent in about 3 minutes.

**5. Run the analytics** once the pipeline has written its results:

```powershell
sbt "runMain news.SourceAnalytics"
```

**6. Open the dashboard.**

```powershell
sbt "runMain news.dashboard.DashboardServer"
```

- Overview: http://localhost:8080
- Hourly Activity: http://localhost:8080/activity.html

### Starting again from zero

Story-matching history is kept in memory, so a restart must replay all articles. Stop `news.Main`, then delete the checkpoints:

```powershell
Remove-Item -Recurse -Force .\checkpoints
```

Spark checkpoints and Kafka topics are separate: to replay into empty topics, delete and recreate the two topics as well.

## Configuration

| Setting | Default | Meaning |
|---|---|---|
| `MONGODB_URI` | `mongodb://localhost:27017` | MongoDB connection string |
| `MONGODB_DATABASE` | `news_tracker` | Database name |
| `DASHBOARD_PORT` | `8080` | Dashboard port |
| `news.Main` argument | `0.25` | Story similarity threshold |
| `ReplayArticles` argument | `1000` | Pause between messages (ms) |

Fixed in the code: Kafka at `localhost:9092`; triggers of 30 s (story matching) and 5 s (delays, hourly activity); 24-hour session gap; 2-hour watermark.

## MongoDB collections

| Collection | Written by | Unique key |
|---|---|---|
| `source_delays` | `DelayStream` | `storyId + sessionStart + source` |
| `hourly_activity` | Hourly activity query | `windowStart + source` |
| `source_stats` | `SourceAnalytics` | replaced on each run |
| `source_head_to_head` | `SourceAnalytics` | replaced on each run |

## Tests and evaluation

The tests are executable objects, run with `runMain`:

| Command | Checks |
|---|---|
| `sbt "runMain news.DelayCalculatorTest"` | First publisher, ranking and delays, including an article that arrives out of order |
| `sbt "runMain news.SourceAnalyticsTest"` | 23 checks on the Spark SQL analytics, including the shared-story bias correction |
| `sbt "runMain news.KafkaReaderLocalTest"` | Parsing and validation, on the earlier March 2021 sample |
| `sbt "runMain news.KafkaReaderTest"` | Live monitor of `news-articles`; needs a running Kafka broker |

The MinHash LSH evaluation compares LSH candidate pairs with exact Jaccard matching (precision, recall, runtime):

```powershell
sbt "runMain news.StoryMatcherEvaluationRunner data/prepared/news_jan_mar_2021"
```

The evaluation uses a threshold of 0.40, separate from the pipeline's 0.25. `evaluation/run-log.txt` is from the earlier March 2021 sample.

## Project structure

```text
data/
  README.md                  dataset source, licence and preparation rules
  prepared/news_jan_mar_2021 dataset used by the pipeline
  prepared/news_march_2021   earlier sample, used by KafkaReaderLocalTest
docs/architecture.png        architecture diagram
evaluation/                  MinHash LSH evaluation
src/main/scala/news/         pipeline, analytics and tests
src/main/scala/news/producer Kafka replay producer
src/main/scala/news/dashboard dashboard server and MongoDB queries
src/main/resources/dashboard dashboard pages (HTML, CSS, JavaScript)
```

## Limitations

- Article text is a description and a short snippet, and timestamps are when NewsAPI observed each article.
- Only 116 of 9,561 story sessions are shared, so rankings rest on a small sample.
- Story-matching state lives in memory and is not restored after a restart.
- Each Kafka topic has one partition.

## Data licence

Babel Briefings, by Felix Leeb (Hugging Face), licensed CC BY-NC-SA 4.0: https://creativecommons.org/licenses/by-nc-sa/4.0/. See `data/README.md`.
