ThisBuild / version := "0.1.0"
ThisBuild / scalaVersion := "2.13.16"

name := "NewsSpeedTracker"

val sparkVersion = "4.0.1"

libraryDependencies ++= Seq(
  "org.apache.spark" %% "spark-core" % sparkVersion,
  "org.apache.spark" %% "spark-sql" % sparkVersion,
  "org.apache.spark" %% "spark-mllib" % sparkVersion,
  "org.apache.spark" %% "spark-sql-kafka-0-10" % sparkVersion,
  "org.mongodb.spark" %% "mongo-spark-connector" % "11.1.0",
  "com.typesafe" % "config" % "1.4.3",
  "org.apache.kafka" % "kafka-clients" % "3.9.0",
)

Compile / run / fork := true

Compile / run / javaOptions += "-Dfile.encoding=UTF-8"
Compile / run / javaOptions ++= Seq("-Duser.language=en", "-Duser.country=US")

scalacOptions ++= Seq(
  "-encoding", "UTF-8",
  "-deprecation",
  "-feature"
)
Compile / unmanagedSourceDirectories += baseDirectory.value / "evaluation"