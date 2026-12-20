package com.example.data

private fun escapeHtml(raw: String): String = buildString(raw.length) {
    for (ch in raw) {
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(ch)
        }
    }
}

fun buildPresentationHtml(deck: PresentationDeck): String {
    val slidesHtml = buildString {
        // Title cover slide
        append(
            """
            <section class="slide active cover">
              <div class="badge">Lumen Deck</div>
              <h1>${escapeHtml(deck.title)}</h1>
              <p class="subtitle">${escapeHtml(deck.subtitle)}</p>
            </section>
            """.trimIndent(),
        )
        deck.slides.forEachIndexed { idx, slide ->
            val bullets = slide.bullets.joinToString("\n") { bullet ->
                "<li>${escapeHtml(bullet)}</li>"
            }
            val notes = if (slide.speakerNotes.isNotBlank()) {
                """<div class="notes"><strong>Speaker note:</strong> ${escapeHtml(slide.speakerNotes)}</div>"""
            } else {
                ""
            }
            append(
                """
                <section class="slide">
                  <div class="slide-num">Slide ${idx + 1} of ${deck.slides.size}</div>
                  <h2>${escapeHtml(slide.title)}</h2>
                  <ul>$bullets</ul>
                  $notes
                </section>
                """.trimIndent(),
            )
        }
    }

    return """
        <!DOCTYPE html>
        <html lang="en">
        <head>
          <meta charset="UTF-8">
          <meta name="viewport" content="width=device-width, initial-scale=1.0">
          <title>${escapeHtml(deck.title)}</title>
          <style>
            * { box-sizing: border-box; margin: 0; padding: 0; }
            body {
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              background: #0F1419;
              color: #F2F4F7;
              min-height: 100vh;
              display: flex;
              flex-direction: column;
            }
            .deck {
              flex: 1;
              display: flex;
              align-items: center;
              justify-content: center;
              padding: 24px;
            }
            .slide {
              display: none;
              width: 100%;
              max-width: 780px;
              min-height: 400px;
              background: linear-gradient(145deg, #172026 0%, #11161C 100%);
              border: 1px solid #26323B;
              border-radius: 22px;
              padding: 36px;
              box-shadow: 0 24px 60px rgba(0, 0, 0, 0.45);
              flex-direction: column;
              justify-content: center;
              gap: 18px;
            }
            .slide.active { display: flex; }
            .slide.cover { text-align: center; align-items: center; }
            .badge {
              display: inline-block;
              background: rgba(45, 212, 191, 0.16);
              color: #5EEAD4;
              border: 1px solid rgba(45, 212, 191, 0.35);
              padding: 6px 14px;
              border-radius: 999px;
              font-size: 12px;
              font-weight: 600;
              letter-spacing: 0.06em;
              text-transform: uppercase;
            }
            .slide-num {
              color: #5EEAD4;
              font-size: 12px;
              font-weight: 600;
              letter-spacing: 0.08em;
              text-transform: uppercase;
            }
            h1 { font-size: clamp(28px, 5vw, 44px); line-height: 1.15; letter-spacing: -0.02em; }
            h2 { font-size: clamp(22px, 4vw, 32px); line-height: 1.2; color: #FFFFFF; }
            .subtitle { color: #A6B1C2; font-size: 18px; max-width: 560px; line-height: 1.5; }
            ul { list-style: none; display: flex; flex-direction: column; gap: 12px; margin-top: 4px; }
            li {
              position: relative;
              padding-left: 22px;
              font-size: 17px;
              line-height: 1.48;
              color: #E2E8F0;
            }
            li::before {
              content: "";
              position: absolute;
              left: 0;
              top: 9px;
              width: 8px;
              height: 8px;
              border-radius: 50%;
              background: #2DD4BF;
            }
            .notes {
              margin-top: 12px;
              padding: 12px 14px;
              border-left: 3px solid #2DD4BF;
              background: rgba(255, 255, 255, 0.04);
              border-radius: 8px;
              font-size: 13px;
              color: #9AA3B2;
              line-height: 1.45;
            }
            .controls {
              display: flex;
              align-items: center;
              justify-content: space-between;
              padding: 16px 24px 24px;
              max-width: 828px;
              width: 100%;
              margin: 0 auto;
              gap: 12px;
            }
            button {
              background: #1E2730;
              color: #F2F4F7;
              border: 1px solid #32404E;
              padding: 12px 20px;
              border-radius: 12px;
              font-size: 15px;
              font-weight: 600;
              cursor: pointer;
              min-width: 100px;
            }
            button.primary { background: #2DD4BF; color: #042622; border-color: #2DD4BF; }
            button:disabled { opacity: 0.4; cursor: default; }
            .counter { color: #9AA3B2; font-size: 14px; font-weight: 500; }
          </style>
        </head>
        <body>
          <main class="deck">$slidesHtml</main>
          <footer class="controls">
            <button id="prev" onclick="move(-1)">Previous</button>
            <span class="counter" id="counter">1 / ${deck.slides.size + 1}</span>
            <button class="primary" id="next" onclick="move(1)">Next</button>
          </footer>
          <script>
            const slides = Array.from(document.querySelectorAll('.slide'));
            let index = 0;
            function render() {
              slides.forEach((s, i) => s.classList.toggle('active', i === index));
              document.getElementById('counter').textContent = (index + 1) + ' / ' + slides.length;
              document.getElementById('prev').disabled = index === 0;
              document.getElementById('next').disabled = index === slides.length - 1;
            }
            function move(delta) {
              index = Math.max(0, Math.min(slides.length - 1, index + delta));
              render();
            }
            document.addEventListener('keydown', (e) => {
              if (e.key === 'ArrowRight' || e.key === ' ') move(1);
              if (e.key === 'ArrowLeft') move(-1);
            });
            render();
          </script>
        </body>
        </html>
    """.trimIndent()
}
