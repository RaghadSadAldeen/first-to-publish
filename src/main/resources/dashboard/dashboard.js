const charts = {};

let allStoryRecords = [];
let storyGroups = new Map();
let refreshing = false;

let activeFilters = {
    source: "",
    from: "",
    to: ""
};

const BLUE = "#2563eb";
const LIGHT_BLUE = "#60a5fa";
const GREEN = "#15803d";

const $ = id => document.getElementById(id);

function setText(id, value) {
    $(id).textContent = value;
}

function formatNumber(value) {
    return mongoNumber(value).toLocaleString("en-US");
}

function formatMinutes(value) {
    return mongoNumber(value).toFixed(2);
}

function showError(message) {
    $("errorMessage").textContent = message;
    $("errorMessage").hidden = false;
}

function clearError() {
    $("errorMessage").hidden = true;
}

function setConnection(connected) {
    const status = $("connectionStatus");

    status.textContent = connected
        ? "Connected to MongoDB"
        : "Connection or refresh error";

    status.className = connected
        ? "connected"
        : "disconnected";
}

function renderChart(id, config) {
    if (charts[id]) {
        charts[id].destroy();
    }

    charts[id] = new Chart($(id), config);
}

function renderBarChart(id, labels, values, label, horizontal = true) {
    renderChart(id, {
        type: "bar",

        data: {
            labels,

            datasets: [{
                label,
                data: values,
                backgroundColor: BLUE,
                borderRadius: 4,
                maxBarThickness: 35
            }]
        },

        options: {
            responsive: true,
            maintainAspectRatio: false,
            animation: false,
            indexAxis: horizontal ? "y" : "x",

            plugins: {
                legend: {
                    display: false
                }
            },

            scales: {
                x: {
                    beginAtZero: true,
                    grid: {
                        color: "#e2e8f0"
                    }
                },

                y: {
                    beginAtZero: true,
                    grid: {
                        display: false
                    }
                }
            }
        }
    });
}

function populateSources(stats) {
    const select = $("sourceFilter");
    const previous = select.value;

    select.replaceChildren(
        new Option("All Sources", "")
    );

    const sources = [...new Set(
        stats.map(row => row.source)
    )].sort();

    sources.forEach(source => {
        select.add(new Option(source, source));
    });

    select.value = previous;
}

function getStoryKey(record) {
    const session = mongoDate(record.sessionStart);

    return JSON.stringify([
        record.storyId,
        session ? session.toISOString() : ""
    ]);
}

function groupStories(records) {
    const groups = new Map();

    records.forEach(record => {
        const key = getStoryKey(record);

        if (!groups.has(key)) {
            groups.set(key, []);
        }

        groups.get(key).push(record);
    });

    return groups;
}

function renderKPIs(stats, records, hourly) {
    const groups = groupStories(records);

    const shared = [...groups.values()].filter(group =>
        group.some(record =>
            mongoNumber(record.sourceCount) > 1
        )
    );

    const articleCount = hourly.reduce(
        (sum, row) => sum + mongoNumber(row.articleCount),
        0
    );

    const hasArticleCount = hourly.length > 0 &&
        hourly.every(row => row.articleCount !== undefined);

    setText(
        "totalArticles",
        hasArticleCount ? formatNumber(articleCount) : "—"
    );

    setText("totalStories", formatNumber(groups.size));
    setText("sharedStories", formatNumber(shared.length));

    const sorted = [...stats].sort(
        (a, b) => mongoNumber(a.rank) - mongoNumber(b.rank)
    );

    const fastest = sorted[0];

    setText(
        "fastestSource",
        fastest ? fastest.source : "—"
    );

    setText(
        "fastestDelay",
        fastest
            ? `${formatMinutes(fastest.averageDelayMinutes)} min average`
            : "No available statistics"
    );
}

function renderFirstPublisher(stats) {
    const sorted = [...stats].sort(
        (a, b) =>
            mongoNumber(b.sharedFirstCount) -
            mongoNumber(a.sharedFirstCount)
    );

    renderBarChart(
        "firstPublisherChart",
        sorted.map(row => row.source),
        sorted.map(row => mongoNumber(row.sharedFirstCount)),
        "Shared stories published first"
    );
}

function renderAverageDelay(stats) {
    const sorted = [...stats].sort(
        (a, b) =>
            mongoNumber(a.averageDelayMinutes) -
            mongoNumber(b.averageDelayMinutes)
    );

    renderBarChart(
        "averageDelayChart",
        sorted.map(row => row.source),
        sorted.map(row => mongoNumber(row.averageDelayMinutes)),
        "Average delay (minutes)"
    );
}

function renderDelayDistribution(stats) {
    const fields = [
        "under30Min",
        "from30MinTo2Hours",
        "from2To6Hours",
        "from6To24Hours",
        "over24Hours"
    ];

    const values = fields.map(field =>
        stats.reduce(
            (sum, row) => sum + mongoNumber(row[field]),
            0
        )
    );

    renderBarChart(
        "delayDistributionChart",
        ["< 30 min", "30 min–2 h", "2–6 h", "6–24 h", "24+ h"],
        values,
        "Source records",
        false
    );
}

function appendRow(table, values) {
    const row = document.createElement("tr");

    values.forEach(value => {
        const cell = document.createElement("td");

        cell.textContent = value;
        row.appendChild(cell);
    });

    table.appendChild(row);
}

function renderEmptyTable(table, columns, message) {
    const row = document.createElement("tr");
    const cell = document.createElement("td");

    cell.colSpan = columns;
    cell.textContent = message;

    row.appendChild(cell);
    table.appendChild(row);
}

function renderRanking(stats) {
    const table = $("rankingTable");

    table.replaceChildren();

    const sorted = [...stats].sort(
        (a, b) => mongoNumber(a.rank) - mongoNumber(b.rank)
    );

    if (!sorted.length) {
        renderEmptyTable(table, 8, "No source statistics available.");
        return;
    }

    sorted.forEach(row => {
        appendRow(table, [
            mongoNumber(row.rank),
            row.source,
            formatNumber(row.totalStories),
            formatNumber(row.sharedStories),
            formatNumber(row.sharedFirstCount),
            `${formatMinutes(row.firstPercentage)}%`,
            formatMinutes(row.averageDelayMinutes),
            formatMinutes(row.medianDelayMinutes)
        ]);
    });
}

function populateStories(filteredRecords) {
    const select = $("storySelect");
    const previous = select.value;

    storyGroups = groupStories(allStoryRecords);

    const filteredKeys = new Set(
        filteredRecords.map(getStoryKey)
    );

    const availableStories = [...storyGroups.entries()]
        .filter(([key, records]) =>
            filteredKeys.has(key) &&
            records.some(record =>
                mongoNumber(record.sourceCount) > 1
            )
        )
        .sort((a, b) =>
            String(a[1][0].storyId).localeCompare(
                String(b[1][0].storyId)
            )
        );

    select.replaceChildren(
        new Option("Select a story", "")
    );

    availableStories.forEach(([key, records]) => {
        const record = records[0];

        const label =
            `${record.storyId} — ` +
            `${formatDate(record.sessionStart ?? record.publishedAt)} — ` +
            `${mongoNumber(record.sourceCount)} sources`;

        select.add(new Option(label, key));
    });

    if (availableStories.some(([key]) => key === previous)) {
        select.value = previous;
    } else if (availableStories.length) {
        select.value = availableStories[0][0];
    }

    renderStoryTimeline();
}

function renderStoryTimeline() {
    const key = $("storySelect").value;
    const table = $("storyTable");

    table.replaceChildren();

    const records = [...(storyGroups.get(key) ?? [])]
        .sort((a, b) =>
            mongoNumber(a.rank) - mongoNumber(b.rank)
        );

    if (!records.length) {
        setText("storySummary", "No shared story selected.");

        renderEmptyTable(table, 4, "No story details available.");

        renderBarChart(
            "storyTimelineChart",
            [],
            [],
            "Delay (minutes)"
        );

        return;
    }

    const first = records.find(record =>
        mongoNumber(record.rank) === 1
    );

    setText(
        "storySummary",
        `Story: ${records[0].storyId} | ` +
        `First publisher: ${first?.source ?? "Unknown"} | ` +
        `Sources: ${records.length}`
    );

    records.forEach(record => {
        appendRow(table, [
            mongoNumber(record.rank),
            record.source,
            formatDate(record.publishedAt),
            formatMinutes(record.delayMinutes)
        ]);
    });

    renderChart("storyTimelineChart", {
        type: "scatter",

        data: {
            datasets: [{
                label: "Publishing timeline",

                data: records.map((record, index) => ({
                    x: mongoNumber(record.delayMinutes),
                    y: index
                })),

                backgroundColor: records.map(record =>
                    mongoNumber(record.rank) === 1
                        ? GREEN
                        : LIGHT_BLUE
                ),

                pointRadius: 7,
                pointHoverRadius: 9
            }]
        },

        options: {
            responsive: true,
            maintainAspectRatio: false,
            animation: false,

            plugins: {
                legend: {
                    display: false
                },

                tooltip: {
                    callbacks: {
                        label(context) {
                            const record = records[context.dataIndex];

                            return `${record.source}: ` +
                                `${formatMinutes(record.delayMinutes)} min`;
                        }
                    }
                }
            },

            scales: {
                x: {
                    beginAtZero: true,

                    title: {
                        display: true,
                        text: "Minutes after first publication"
                    }
                },

                y: {
                    type: "linear",
                    min: -0.5,
                    max: records.length - 0.5,
                    reverse: true,

                    ticks: {
                        stepSize: 1,

                        callback(value) {
                            return records[value]?.source ?? "";
                        }
                    }
                }
            }
        }
    });
}

async function refreshDashboard() {
    if (refreshing) return;

    refreshing = true;

    try {
        if (typeof Chart === "undefined") {
            throw new Error("Chart.js could not be loaded.");
        }

        const [health, allStats, allRecords, hourly] =
            await Promise.all([
                API.health(),
                API.getSourceStats(),
                API.getSourceDelays(),
                API.getHourlyActivity(activeFilters)
            ]);

        allStoryRecords = allRecords;

        const filteredRecords = allRecords.filter(record => {
            if (
                activeFilters.source &&
                record.source !== activeFilters.source
            ) {
                return false;
            }

            const date = mongoDate(record.publishedAt);

            if (!date) {
                return !activeFilters.from && !activeFilters.to;
            }

            const day = date.toISOString().slice(0, 10);

            if (activeFilters.from && day < activeFilters.from) {
                return false;
            }

            if (activeFilters.to && day > activeFilters.to) {
                return false;
            }

            return true;
        });

        const stats = allStats.filter(row =>
            !activeFilters.source ||
            row.source === activeFilters.source
        );

        populateSources(allStats);

        renderKPIs(stats, filteredRecords, hourly);
        renderFirstPublisher(stats);
        renderAverageDelay(stats);
        renderDelayDistribution(stats);
        renderRanking(stats);
        populateStories(filteredRecords);

        setConnection(health.status === "connected");

        setText(
            "lastUpdated",
            `Last updated: ${new Date().toLocaleTimeString()}`
        );

        clearError();

    } catch (error) {
        setConnection(false);
        showError(error.message);
        console.error(error);

    } finally {
        refreshing = false;
    }
}

$("applyFilters").addEventListener("click", () => {
    const from = $("fromDate").value;
    const to = $("toDate").value;

    if (from && to && from > to) {
        showError("The start date must be before the end date.");
        return;
    }

    if (refreshing) return;

    activeFilters = {
        source: $("sourceFilter").value,
        from,
        to
    };

    refreshDashboard();
});

$("resetFilters").addEventListener("click", () => {
    if (refreshing) return;

    $("sourceFilter").value = "";
    $("fromDate").value = "";
    $("toDate").value = "";

    activeFilters = {
        source: "",
        from: "",
        to: ""
    };

    refreshDashboard();
});

$("storySelect").addEventListener(
    "change",
    renderStoryTimeline
);

refreshDashboard();

setInterval(refreshDashboard, 10000);