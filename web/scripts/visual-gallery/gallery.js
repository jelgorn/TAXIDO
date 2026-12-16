"use strict";
const { rows } = JSON.parse(document.querySelector("#data").textContent);
const form = document.querySelector("#filters");
const results = document.querySelector("#rows");
const dialog = document.querySelector("#inspection");
const content = document.querySelector("#inspection-content");
const size = row => row.viewport ? `${row.viewport.width} × ${row.viewport.height}`
  : row.dimensions ? `${row.dimensions.join(" × ")} image · viewport unrecorded` : "See original evidence";
const device = row => {
  const width = row.viewport?.width ?? row.dimensions?.[0];
  return width >= 1024 ? "Desktop" : width >= 768 ? "Tablet" : width ? "Mobile" : "Unrecorded";
};
const fields = [
  ["Screen", row => row.screen], ["Viewport", size], ["Device", device], ["Theme", row => row.theme],
  ["State", row => row.state], ["Mode", row => row.mode], ["Test status", row => row.status],
];
function element(tag, label, parent) {
  const node = document.createElement(tag);
  node.textContent = label;
  parent.append(node);
  return node;
}
const selectors = fields.map(([label, getValue]) => {
  const wrapper = element("label", label, form);
  const select = element("select", "", wrapper);
  element("option", "All", select).value = "";
  for (const value of [...new Set(rows.map(getValue))].sort()) element("option", value, select);
  select.addEventListener("change", render);
  return { select, getValue };
});

function show(row) {
  document.querySelector("#inspection-title").textContent = `${row.screen} · ${row.state}`;
  content.replaceChildren();
  const label = row.status === "Historical" ? row.state : "Current candidate";
  for (const picture of [...(row.comparisons ?? []), { ...row, label }]) {
    const figure = element("figure", "", content);
    element("figcaption", `${picture.label} · ${picture.mode} · ${picture.theme} · ${size(picture)} · ${picture.source}`, figure);
    const link = element("a", "", figure);
    link.href = picture.image;
    const image = element("img", "", link);
    image.alt = `${row.screen} · ${picture.label} (open full resolution)`;
    image.src = picture.image;
  }
  document.querySelector("#inspection-note").textContent = row.comparisons?.length
    ? "No regression diff available for this capture."
    : "Historical comparison and regression diff unavailable.";
  dialog.showModal();
}

function render() {
  const selected = rows.filter(row => selectors.every(({ select, getValue }) => !select.value || select.value === getValue(row)));
  document.querySelector("#count").textContent = `${selected.length} of ${rows.length} entries`;
  results.replaceChildren();
  for (const row of selected) {
    const card = element("article", "", results);
    card.dataset.entry = row.id;
    element("h2", row.screen, card);
    element("p", `${row.state} · ${row.status}`, card);
    element("p", `${row.requestedRoute ? row.requestedRoute + " → " : ""}${row.route} · ${row.mode}`, card);
    element("p", `${size(row)} · ${device(row)} · ${row.theme}`, card);
    element("p", `Source ${row.source}`, card);
    element("p", `Fixture ${row.fixture}${row.fixtureTree ? " · " + row.fixtureTree : ""}`, card);
    if (row.limitations) element("p", row.limitations, card);
    if (!row.image) continue;
    const button = element("button", "", card);
    button.className = "thumb";
    button.setAttribute("aria-label", `Inspect ${row.screen} — ${row.state}`);
    const image = element("img", "", button);
    image.src = row.image;
    image.alt = `${row.screen} · ${row.state}`;
    if (row.dimensions) [image.width, image.height] = row.dimensions;
    image.loading = "lazy";
    button.addEventListener("click", () => show(row));
    if (row.status !== "Historical") element("p", row.comparisons?.length ? "Historical comparison available." : "Historical comparison unavailable.", card);
  }
}
render();
