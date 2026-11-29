# First-to-Publish

A news source speed tracker for the Big Data Engineering course (10672333).

The system will group similar articles into stories, identify the earliest
publisher among monitored sources, and measure other sources' publication delays.

## Current Status

This repository contains the initial project structure.

The Kafka pipeline, similarity detection, delay calculations, MongoDB storage,
analytics, and dashboard are not implemented yet.

## Team and Responsibilities

| Part | Member | Responsibility |
|------|--------|----------------|
| 1 | Raghad | Select, standardise, and document the news dataset |
| 2 | Farah | Set up Kafka and implement configurable article replay |
| 3 | Wijdan | Read Kafka records in Spark and prepare article fields |
| 4 | Lujain | Implement MinHash LSH, story assignment, and evaluation |
| 5 | Raghad | Implement streaming state, windows, watermark, and delays |
| 6 | Farah | Implement MongoDB storage, indexes, and result updates |
| 7 | Wijdan | Implement Spark SQL analysis and correctness checks |
| 8 | Lujain | Build the dashboard and verify displayed results |

All members contribute to integration, documentation, the report, and the demo.

## Planned Data Flow

News dataset → Python producer → Kafka → Spark Structured Streaming
→ story matching → delay calculation → MongoDB → Spark SQL → dashboard

## Development Environment

- Java 21
- Scala 2.13.16
- Apache Spark 4.0.1
- sbt 1.11.6
- IntelliJ IDEA with the Scala plugin, or another suitable editor

Scala dependencies are declared in `build.sbt`.
Python dependencies will be documented when the producer and dashboard are implemented.

## Project Structure

```text
NewsSpeedTracker/
├── build.sbt
├── project/
│   └── build.properties
├── README.md
├── .gitignore
├── data/
├── producer/
├── evaluation/
├── dashboard/
├── docs/
└── src/main/
    ├── resources/
    │   └── application.conf
    └── scala/news/
        ├── Main.scala
        ├── Models.scala
        ├── DataPreparation.scala
        ├── KafkaReader.scala
        ├── StoryMatcher.scala
        ├── DelayCalculator.scala
        ├── MongoSink.scala
        └── SourceAnalytics.scala
```

`docker-compose.yml` will be added during infrastructure implementation.

## Build

Run from the project root:

```bash
sbt compile
```

## Run the Starter Application

```bash
sbt "runMain news.Main"
```

The starter application only prints a startup message.
It does not start the planned processing pipeline.

## Configuration

Initial local connection settings are in:

```text
src/main/resources/application.conf
```

Kafka and MongoDB must be started separately when their integration is implemented.
Do not commit passwords, credentials, or private connection strings.

## Data

The project will use a public news dataset in one language with overlapping
coverage from at least three sources.

The dataset has not been selected yet. Its source, licence, schema, and
preparation steps will be documented in `data/README.md`.

## Collaboration

- Use the shared versions declared in `build.sbt`.
- Agree on input and output schemas before integrating components.
- Develop components using small test fixtures.
- Commit each member's work to the shared repository.
- Cite external code and data, and acknowledge AI assistance in the final report.