const toggle = document.querySelector("#toggle-password");
const password = document.querySelector("#id_password");
toggle.hidden = false;

toggle.addEventListener("click", () => {
  const show = password.type === "password";
  password.type = show ? "text" : "password";
  toggle.setAttribute("aria-pressed", String(show));
});
