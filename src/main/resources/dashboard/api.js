const API = {
    async request(endpoint, filters = {}) {
        const params = new URLSearchParams();

        Object.entries(filters).forEach(([key, value]) => {
            if (value !== undefined && value !== null && value !== "") {
                params.set(key, value);
            }
        });

        const query = params.toString();
        const url = `/api/${endpoint}${query ? `?${query}` : ""}`;

        const response = await fetch(url, {
            cache: "no-store"
        });

        if (!response.ok) {
            throw new Error(`API request failed: ${response.status}`);
        }

        return response.json();
    },

    health() {
        return this.request("health");
    },

    getSourceStats(source = "") {
        return this.request("source-stats", { source });
    },

    getSourceDelays(filters = {}) {
        return this.request("source-delays", filters);
    },

    getHourlyActivity(filters = {}) {
        return this.request("hourly-activity", filters);
    },

    getHeadToHead() {
        return this.request("head-to-head");
    }
};

function mongoNumber(value) {
    if (value === null || value === undefined) {
        return 0;
    }

    if (typeof value === "object") {
        value =
            value.$numberDecimal ??
            value.$numberLong ??
            value.$numberInt ??
            value.$numberDouble;
    }

    const number = Number(value);

    return Number.isFinite(number) ? number : 0;
}

function mongoDate(value) {
    if (!value) return null;

    if (typeof value === "object") {
        value = value.$date ?? value;

        if (typeof value === "object") {
            value = Number(value.$numberLong);
        }
    }

    const date = new Date(value);

    return Number.isNaN(date.getTime()) ? null : date;
}

function formatDate(value) {
    const date = mongoDate(value);

    return date
        ? date.toISOString().replace("T", " ").slice(0, 19)
        : "—";
}