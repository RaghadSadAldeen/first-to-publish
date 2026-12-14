// Hourly Activity page (Part 5 data: MongoDB collection hourly_activity)

const charts = {};
const knownSources = new Set();
let refreshing = false;

let activeFilters = {
    source: "",
    from: "",
    to: ""
};

const BLUE = "#2563eb";

const $ = id => document.getElementById(id);

function setText(id, value) {
    $(id).textContent = value;
}

function formatNumber(value) {
    return Number(value).toLocaleString("en-US");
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

    status.className = connected ? "connected" : "disconnected";
}

function renderChart(id, config) {
    if (charts[id]) {
        charts[id].destroy();
    }

    charts[id] = new Chart($(id), config);
}

// Adds up the hourly documents: one document = one source in one hour.
function summarise(records) {
    const byHour = new Array(24).fill(0);
    const byDay = new Map();
    const bySource = new Map();
    let total = 0;

    records.forEach(record => {
        const start = mongoDate(record.windowStart);
        const count = mongoNumber(record.articleCount);

        if (!start || count <= 0) return;

        total += count;

        byHour[start.getUTCHours()] += count;

        const day = start.toISOString().slice(0, 10);
        byDay.set(day, (byDay.get(day) ?? 0) + count);

        const source = bySource.get(record.source) ?? { articles: 0, hours: 0 };
        source.articles += count;
        source.hours += 1;
        bySource.set(record.source, source);
    });

    return { total, byHour, byDay, bySource };
}

// Keeps every source seen so far in the dropdown, even while one is filtered.
function populateSources(records) {
    records.forEach(record => {
        if (record.source) knownSources.add(record.source);
    });

    const select = $("sourceFilter");
    const previous = select.value;

    select.innerHTML = "";

    const all = document.createElement("option");
    all.value = "";
    all.textContent = "All Sources";
    select.appendChild(all);

    [...knownSources].sort().forEach(source => {
        const option = document.createElement("option");
        option.value = source;
        option.textContent = source;
        select.appendChild(option);
    });

    select.value = previous;
}

function renderKPIs(summary) {
    setText("totalArticles", formatNumber(summary.total));

    const top = [...summary.bySource.entries()]
        .sort((a, b) => b[1].articles - a[1].articles)[0];

    setText("topSource", top ? top[0] : "—");
    setText("topSourceCount", top ? `${formatNumber(top[1].articles)} articles` : "Articles");

    const busiestCount = Math.max(...summary.byHour);
    const busiestHour = summary.byHour.indexOf(busiestCount);

    setText("busiestHour", summary.total ? `${String(busiestHour).padStart(2, "0")}:00` : "—");
    setText("busiestHourCount", summary.total ? `${formatNumber(busiestCount)} articles` : "Articles");

    const day = [...summary.byDay.entries()]
        .sort((a, b) => b[1] - a[1])[0];

    setText("busiestDay", day ? day[0] : "—");
    setText("busiestDayCount", day ? `${formatNumber(day[1])} articles` : "Articles");
}

function renderHourOfDay(summary) {
    renderChart("hourOfDayChart", {
        type: "bar",
        data: {
            labels: summary.byHour.map((_, hour) => String(hour).padStart(2, "0")),
            datasets: [{
                label: "Articles",
                data: summary.byHour,
                backgroundColor: BLUE,
                borderRadius: 4
            }]
        },
        options: {
            responsive: true,
            maintainAspectRatio: false,
            animation: false,
            plugins: { legend: { display: false } },
            scales: { y: { beginAtZero: true } }
        }
    });
}

function renderPerDay(summary) {
    const days = [...summary.byDay.keys()].sort();

    renderChart("perDayChart", {
        type: "line",
        data: {
            labels: days,
            datasets: [{
                label: "Articles",
                data: days.map(day => summary.byDay.get(day)),
                borderColor: BLUE,
                backgroundColor: "rgba(37, 99, 235, 0.1)",
                fill: true,
                pointRadius: 0,
                tension: 0.3
            }]
        },
        options: {
            responsive: true,
            maintainAspectRatio: false,
            animation: false,
            plugins: { legend: { display: false } },
            scales: {
                y: { beginAtZero: true },
                x: { ticks: { maxTicksLimit: 12 } }
            }
        }
    });
}

function renderSourceTable(summary) {
    const table = $("sourceTable");
    table.innerHTML = "";

    const rows = [...summary.bySource.entries()]
        .sort((a, b) => b[1].articles - a[1].articles);

    if (rows.length === 0) {
        const row = document.createElement("tr");
        const cell = document.createElement("td");
        cell.colSpan = 5;
        cell.textContent = "No hourly activity yet. Start news.Main to stream articles.";
        row.appendChild(cell);
        table.appendChild(row);
        return;
    }

    rows.forEach(([source, stats], index) => {
        const row = document.createElement("tr");

        [
            index + 1,
            source,
            formatNumber(stats.articles),
            `${(100 * stats.articles / summary.total).toFixed(1)}%`,
            formatNumber(stats.hours)
        ].forEach(value => {
            const cell = document.createElement("td");
            cell.textContent = value;
            row.appendChild(cell);
        });

        table.appendChild(row);
    });
}

async function refreshActivity() {
    if (refreshing) return;

    refreshing = true;

    try {
        const [health, records] = await Promise.all([
            API.health(),
            API.getHourlyActivity(activeFilters)
        ]);

        populateSources(records);

        const summary = summarise(records);

        renderKPIs(summary);
        renderHourOfDay(summary);
        renderPerDay(summary);
        renderSourceTable(summary);

        setConnection(health.status === "connected");
        setText("lastUpdated", `Last updated: ${new Date().toLocaleTimeString()}`);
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

    refreshActivity();
});

$("resetFilters").addEventListener("click", () => {
    if (refreshing) return;

    $("sourceFilter").value = "";
    $("fromDate").value = "";
    $("toDate").value = "";

    activeFilters = { source: "", from: "", to: "" };

    refreshActivity();
});

refreshActivity();

setInterval(refreshActivity, 10000);