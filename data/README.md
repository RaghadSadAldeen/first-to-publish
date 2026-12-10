# Prepared News Dataset

## Source and Attribution

Dataset: Babel Briefings  
Creator: Felix Leeb  
Source: https://huggingface.co/datasets/felixludos/babel-briefings  
Licence: CC BY-NC-SA 4.0  
Licence URL: https://creativecommons.org/licenses/by-nc-sa/4.0/

Input file:
data/raw/babel-briefings-v1-gb (1).json

The original dataset was collected through NewsAPI.
Publication timestamps use UTC.

## Selected Sample

Language: English  
Publication period: January–March 2021, using UTC

Sources (nine UK national news sources):
- Daily Mail
- Mirror Online
- The Guardian
- BBC News
- Express
- Telegraph.co.uk
- The Sun
- Sky.com
- Independent

## Why This Sample

The project compares which source publishes the same story first, so the
sample must contain stories covered by more than one source.

An earlier sample (BBC News, The Guardian and Sky.com, March 2021,
1,230 articles) contained no cross-source story at the matching threshold
of 0.40, and only 18 at a threshold of 0.20. There was almost nothing to
compare.

- **Nine sources:** the raw file has 1,427 sources, most of them specialised
  (gaming, sport, local news) that rarely cover the same events. We kept the
  largest national general-news sources, which overlap the most.
- **Three months:** enough shared stories for rankings and charts, while a
  full replay through Kafka and Spark still runs in minutes.
- **Scale for MinHash LSH:** 9,885 articles give about 49 million possible
  pairs, so comparing every pair exactly becomes expensive.

Cross-source stories in the new sample (exact token Jaccard on title and
text, sources at most 48 hours apart, checked during data selection):

| Similarity threshold | Old sample | New sample |
|---:|---:|---:|
| 0.40 | 0 | 15 |
| 0.25 | 10 | 165 |
| 0.20 | 18 | 316 |

The final number of stories depends on the threshold chosen in the
story-matching component.

## Preparation Results

- Selected articles: 10,115
- Excluded incomplete articles: 27
- Additional versions of repeated URLs removed: 203
- Final articles: 9,885

Final source counts:
- Daily Mail: 2,387
- Mirror Online: 1,419
- The Guardian: 1,367
- BBC News: 1,225
- Express: 794
- Telegraph.co.uk: 759
- The Sun: 743
- Sky.com: 625
- Independent: 566

## Preparation Rules

1. Select English records from the nine sources.
2. Select publication times within January–March 2021.
3. Map records to the shared output fields.
4. Remove the publisher name from the end of titles
   (for example `" - The Guardian"`), so it does not affect text similarity.
5. Exclude records with missing required values.
6. Keep the earliest complete observed version per URL within the sample.
7. Sort by publication time, then article ID.
8. Write one JSON Lines data file.

The earliest observed version is not proof of the original first publication.
Cross-source story grouping will be evaluated in the similarity component.

## Output Fields

| Field | Meaning |
|-------|---------|
| articleId | Original dataset ID prefixed with babel- |
| source | News source name |
| title | Article headline, without the publisher name |
| text | Description and available content snippet combined |
| url | Article URL |
| publishedAt | UTC publication timestamp |

The text field contains a summary and snippet, not the full article.

## Reproduce

From the project root:

```bash
sbt "runMain news.DataPreparation"
```

## Prepared Output

data/prepared/news_jan_mar_2021/

The file matching `part-*.json` contains one article per line.
`_SUCCESS` marks successful Spark output.

These historical articles will be replayed gradually into Kafka.
The raw download is excluded from Git.