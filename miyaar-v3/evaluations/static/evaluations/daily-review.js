const review = document.querySelector("#daily-review");
const total = document.querySelector("#review-total");
const progress = document.querySelector("#review-progress");
review.classList.add("rubric-js");
const rows = [...review.querySelectorAll(".rubric-row")];

function updateRow(row) {
  const checked = row.querySelector("[data-answer]:checked");
  const note = row.querySelector(".row-note");
  const answer = checked ? checked.value : "";
  const hasText = note.querySelector("textarea").value.trim() !== "";
  const open = answer === "no" || (row.hasAttribute("data-note-on-yes") && answer === "yes") || hasText || note.classList.contains("open");
  note.classList.toggle("open", open);
  row.classList.toggle("answered", answer !== "");
  row.classList.toggle("is-no", answer === "no");
}

function updateTotal() {
  const selected = [...review.querySelectorAll("[data-answer]:checked")];
  const applicable = selected.filter(field => field.value !== "unspecified");
  const yes = applicable.filter(field => field.value === "yes").length;
  total.value = applicable.length ? (100 * yes / applicable.length).toLocaleString("ar", {maximumFractionDigits: 2}) + "٪" : "—";
  progress.value = selected.length.toLocaleString("ar");
}

review.addEventListener("change", event => {
  const row = event.target.closest(".rubric-row");
  if (row) updateRow(row);
  updateTotal();
});
rows.forEach(updateRow);
updateTotal();
