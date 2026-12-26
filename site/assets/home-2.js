// The home page's stage (the sample sentence, dictated and cleaned up) and its recordings.
// Everything reads fine without this.
document.documentElement.classList.add("js");
var still = matchMedia("(prefers-reduced-motion: reduce)").matches;

// ---- The stage ----
(function () {
  var stage = document.querySelector(".stage");
  if (!stage) return;
  var said = stage.querySelector(".said"), status = stage.querySelector(".status"), mic = stage.querySelector(".mic");
  var chips = stage.querySelectorAll(".chips button");
  var marked = said.innerHTML, raw = stage.dataset.raw, clean = "";
  var timers = [], run = 0;
  mic.hidden = false;

  function later(ms, what) { var mine = run; timers.push(setTimeout(function () { if (mine === run) what(); }, ms)); }
  function state(name, note) {
    stage.dataset.state = name;
    status.hidden = !note;
    status.textContent = note || "";
  }
  function unpress() { chips.forEach(function (c) { c.setAttribute("aria-pressed", "false"); }); }

  // The cleaned-up sentence, as plain text: the marked-up one without what was struck.
  (function () {
    var copy = said.cloneNode(true);
    copy.querySelectorAll("del").forEach(function (d) { d.remove(); });
    clean = copy.textContent.trim();
  })();

  function done() {
    said.className = "said";
    said.textContent = clean;
    state("done");
  }

  // Dictate: the words appear as heard, then are cleaned up where they stand.
  function play() {
    run++; timers.forEach(clearTimeout); timers = [];
    unpress();
    if (still) { said.className = "said"; said.innerHTML = marked; state("done"); return; }
    state("listening", "Listening…");
    said.className = "said spoken";
    said.textContent = "";
    var words = raw.split(" ").map(function (word) {
      var span = document.createElement("span");
      span.className = "w"; span.textContent = word;
      said.append(span, " ");
      return span;
    });
    var at = 500;
    words.forEach(function (span) {
      later(at, function () { span.classList.add("on"); });
      at += /^(um|uh)$/.test(span.textContent) ? 300 : 115;
    });
    later(at + 450, function () {
      state("cleaning", "Cleaning up…");
      said.className = "said cleaning";
      said.innerHTML = marked;
    });
    later(at + 2500, function () { said.classList.add("settled"); });
    later(at + 3500, done);
  }

  // The buttons: tapping the lit one goes back to the plain cleanup, as in the app.
  chips.forEach(function (chip) {
    chip.addEventListener("click", function () {
      var on = chip.getAttribute("aria-pressed") !== "true";
      unpress();
      chip.setAttribute("aria-pressed", String(on));
      said.classList.add("swap");
      run++;
      later(still ? 0 : 140, function () {
        said.className = "said" + (on && chip.hasAttribute("data-spoken") ? " spoken" : "");
        said.textContent = on ? chip.dataset.text : clean;
      });
    });
  });
  mic.addEventListener("click", function () {
    if (stage.dataset.state === "listening" || stage.dataset.state === "cleaning") { run++; done(); } else play();
  });
  play();
})();

// ---- Recordings play while they're on screen, unless the reader prefers less motion. ----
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
