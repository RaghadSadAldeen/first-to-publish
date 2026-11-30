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
Publication period: March 2021, using UTC

Sources:
- The Guardian
- BBC News
- Sky.com

## Preparation Results

- Selected articles: 1,288
- Excluded incomplete articles: 7
- Additional versions of repeated URLs removed: 51
- Final articles: 1,230

Final source counts:
- The Guardian: 541
- BBC News: 477
- Sky.com: 212

## Preparation Rules

1. Select English records from the three sources.
2. Select publication times within March 2021.
3. Map records to the shared output fields.
4. Exclude records with missing required values.
5. Keep the earliest complete observed version per URL within the sample.
6. Sort by publication time, then article ID.
7. Write one JSON Lines data file.

The earliest observed version is not proof of the original first publication.
Cross-source story grouping will be evaluated in the similarity component.

## Output Fields

| Field | Meaning |
|-------|---------|
| articleId | Original dataset ID prefixed with babel- |
| source | News source name |
| title | Article headline |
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

data/prepared/news_march_2021/

The file matching `part-*.json` contains one article per line.
`_SUCCESS` marks successful Spark output.

These historical articles will be replayed gradually into Kafka.
The raw download is excluded from Git.