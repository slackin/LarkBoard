// The home page's recordings and the button strip. Everything reads fine without this.
document.documentElement.classList.add("js");

// Recordings play while they're on screen, unless the reader prefers less motion.
var still = matchMedia("(prefers-reduced-motion: reduce)").matches;
document.querySelectorAll(".phone video").forEach(function (video) {
  var button = video.closest(".phone").querySelector("button");
  var stopped = still;
  video.controls = false;
  button.hidden = false;
  function label() { button.textContent = video.paused ? "Play" : "Pause"; }
  video.addEventListener("play", label);
  video.addEventListener("pause", label);
  button.addEventListener("click", function () {
    stopped = !video.paused;
    if (stopped) video.pause(); else video.play();
  });
  new IntersectionObserver(function (seen) {
    if (seen[0].isIntersecting && !stopped) video.play().catch(label); else if (!seen[0].isIntersecting) video.pause();
  }, { threshold: 0.35 }).observe(video);
  label();
});

// The strip: tapping the lit button goes back to the plain cleanup, as in the app.
var typed = document.querySelector(".typed"), plain = typed.textContent;
var buttons = document.querySelectorAll(".strip button");
buttons.forEach(function (b) {
  b.addEventListener("click", function () {
    var on = b.getAttribute("aria-pressed") !== "true";
    buttons.forEach(function (o) { o.setAttribute("aria-pressed", "false"); });
    b.setAttribute("aria-pressed", String(on));
    typed.textContent = on ? b.dataset.text : plain;
  });
});
