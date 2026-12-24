// The site for search engines and AI answers. The site draws itself in the browser, so its one index.html says
// nothing to a crawler that doesn't run JavaScript, which is most AI crawlers. After each build this writes:
//
// - a page of HTML for every address the site has (`/`, `/docs`, `/docs/<slug>`), each with its own title, description,
//   canonical address, social card and structured data, and its words already in it: the docs page's markdown, or for
//   home the introduction and the custom-ROM questions. React replaces those words with the real page when it starts;
// - each docs page as plain markdown beside it (`/docs/<slug>.md`), and `llms.txt` and `llms-full.txt` listing and
//   holding them, for AI tools;
// - `sitemap.xml` and `robots.txt`.
//
// web/serve.ts serves `<address>/index.html` for an address, and a 404 for one the site doesn't have.
// Titles and descriptions come from src/site/seo.ts, which the pages use too.

import { mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { marked, type Token, type Tokens } from "marked";
import type { Plugin } from "vite";
import { docPath, docTitle, HOME_DESCRIPTION, HOME_TITLE, SITE } from "./src/site/seo";

const CONTENT = join(import.meta.dirname, "src/docs/content");
const REPO = "https://github.com/M4cs/r1os";
const IMAGE = `${SITE}/media/r1os-overview.png`;
const IMAGE_ALT = "r1os on a Rabbit R1: first run, every day and the built-in tools, as real screens.";
const KEYWORDS = [
  "Rabbit R1 custom ROM",
  "Rabbit R1 custom OS",
  "custom Rabbit R1 firmware",
  "Rabbit R1 ROM",
  "rabbitOS alternative",
  "Rabbit R1 Android 15",
  "Rabbit R1 Claude Code",
  "Rabbit R1 Codex",
  "r1os",
];
/** The docs' groups, in the sidebar's order (src/docs/content.ts). */
const GROUPS = ["start", "the os", "build", "extend", "contribute"];
/** The custom-ROM questions, which home and its own page give as FAQ structured data. */
const FAQ_SLUG = "custom-rom";

interface Doc {
  slug: string;
  title: string;
  description: string;
  body: string;
}

interface Page {
  path: string;
  title: string;
  description: string;
  type: "website" | "article";
  html: string;
  data: object[];
}

const esc = (s: string) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");

function readDocs(): Doc[] {
  return readdirSync(CONTENT)
    .filter((f) => f.endsWith(".md"))
    .map((f) => {
      const src = readFileSync(join(CONTENT, f), "utf8");
      const m = src.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n?/);
      const meta: Record<string, string> = {};
      for (const line of m?.[1]?.split(/\r?\n/) ?? []) {
        const kv = line.match(/^([\w-]+):\s*(.*)$/);
        if (kv) meta[kv[1]!] = kv[2]!.replace(/^["']|["']$/g, "");
      }
      const slug = f.replace(/\.md$/, "");
      return { slug, title: meta.title ?? slug, description: meta.description ?? "", body: m ? src.slice(m[0].length) : src, group: meta.group ?? "start", order: Number(meta.order ?? 99) };
    })
    .sort((a, b) => GROUPS.indexOf(a.group) - GROUPS.indexOf(b.group) || a.order - b.order);
}

/** A token's words, without markup. */
function plain(tokens: Token[] | undefined): string {
  if (!tokens) return "";
  return tokens
    .map((t) => {
      if (t.type === "list") return (t as Tokens.List).items.map((i) => plain(i.tokens)).join(" ");
      if (t.type === "table") return "";
      if ("tokens" in t && t.tokens) return plain(t.tokens);
      return "text" in t ? String(t.text) : "";
    })
    .join(" ")
    .replace(/\s+/g, " ")
    .trim();
}

/** The questions (headings that end in "?") and the words that answer them. */
function questions(body: string): { q: string; a: string }[] {
  const out: { q: string; a: string; parts: Token[] }[] = [];
  for (const t of marked.lexer(body)) {
    if (t.type === "heading" && (t as Tokens.Heading).depth === 2) {
      const q = plain((t as Tokens.Heading).tokens);
      if (q.endsWith("?")) out.push({ q, a: "", parts: [] });
      else out.push({ q: "", a: "", parts: [] });
    } else out.at(-1)?.parts.push(t);
  }
  return out.filter((x) => x.q).map((x) => ({ q: x.q, a: plain(x.parts) }));
}

function faqData(qs: { q: string; a: string }[]): object {
  return {
    "@type": "FAQPage",
    mainEntity: qs.map(({ q, a }) => ({ "@type": "Question", name: q, acceptedAnswer: { "@type": "Answer", text: a } })),
  };
}

const website = {
  "@type": "WebSite",
  "@id": `${SITE}/#website`,
  name: "r1os",
  alternateName: ["r1 os", "R1OS"],
  url: `${SITE}/`,
  description: HOME_DESCRIPTION,
  inLanguage: "en",
};

const software = {
  "@type": "SoftwareApplication",
  "@id": `${SITE}/#software`,
  name: "r1os",
  alternateName: ["r1 os", "r1os custom ROM"],
  description: HOME_DESCRIPTION,
  applicationCategory: "Operating system",
  operatingSystem: "Rabbit R1 (Android 15)",
  url: `${SITE}/`,
  image: IMAGE,
  screenshot: IMAGE,
  downloadUrl: `${REPO}/releases`,
  installUrl: `${SITE}/docs/start`,
  softwareHelp: { "@type": "CreativeWork", url: `${SITE}/docs` },
  license: "https://opensource.org/licenses/MIT",
  isAccessibleForFree: true,
  offers: { "@type": "Offer", price: "0", priceCurrency: "USD" },
  keywords: KEYWORDS.join(", "),
  sameAs: [REPO],
};

function pages(docs: Doc[]): Page[] {
  const faq = docs.find((d) => d.slug === FAQ_SLUG);
  const qs = faq ? questions(faq.body) : [];
  const intro = docs.find((d) => d.slug === "introduction");
  const introHtml = intro ? (marked.parse(intro.body.replace(/^\s*# .*\n/, ""), { async: false }) as string) : "";

  const home: Page = {
    path: "/",
    title: HOME_TITLE,
    description: HOME_DESCRIPTION,
    type: "website",
    data: [website, software, ...(qs.length ? [faqData(qs)] : [])],
    html: [
      `<h1>r1os: an open-source custom OS for the Rabbit R1</h1>`,
      `<p>${esc(HOME_DESCRIPTION)}</p>`,
      `<p><a href="/docs/start">Install r1os</a> · <a href="/docs/develop#the-simulator">Try the simulator</a> · <a href="${REPO}">Source on GitHub</a></p>`,
      introHtml,
      qs.length ? `<h2>Rabbit R1 custom ROM: questions and answers</h2>` : "",
      ...qs.map(({ q, a }) => `<h3>${esc(q)}</h3><p>${esc(a)}</p>`),
      `<h2>Docs</h2><ul>${docs.map((d) => `<li><a href="${docPath(d.slug)}">${esc(d.title)}</a>: ${esc(d.description)}</li>`).join("")}</ul>`,
    ].join("\n"),
  };

  const docPages = docs.map((d): Page => {
    const path = docPath(d.slug);
    const title = d.slug === "introduction" ? docTitle("Docs") : docTitle(d.title);
    return {
      path,
      title,
      description: d.description,
      type: "article",
      html: marked.parse(d.body, { async: false }) as string,
      data: [
        {
          "@type": "TechArticle",
          headline: d.title,
          description: d.description,
          url: `${SITE}${path}`,
          image: IMAGE,
          inLanguage: "en",
          isPartOf: { "@id": `${SITE}/#website` },
          about: { "@id": `${SITE}/#software` },
        },
        {
          "@type": "BreadcrumbList",
          itemListElement: [
            { "@type": "ListItem", position: 1, name: "r1os", item: `${SITE}/` },
            { "@type": "ListItem", position: 2, name: "Docs", item: `${SITE}/docs` },
            ...(d.slug === "introduction" ? [] : [{ "@type": "ListItem", position: 3, name: d.title, item: `${SITE}${path}` }]),
          ],
        },
        ...(d.slug === FAQ_SLUG && qs.length ? [faqData(qs)] : []),
        ...(d.slug === "introduction" ? [website, software] : []),
      ],
    };
  });
  return [home, ...docPages];
}

function head(p: Page): string {
  const url = `${SITE}${p.path}`;
  const ld = JSON.stringify({ "@context": "https://schema.org", "@graph": p.data }).replace(/</g, "\\u003c");
  return [
    `<title>${esc(p.title)}</title>`,
    `<meta name="description" content="${esc(p.description)}" />`,
    `<link rel="canonical" href="${url}" />`,
    `<meta property="og:type" content="${p.type}" />`,
    `<meta property="og:site_name" content="r1os" />`,
    `<meta property="og:title" content="${esc(p.title)}" />`,
    `<meta property="og:description" content="${esc(p.description)}" />`,
    `<meta property="og:url" content="${url}" />`,
    `<meta property="og:image" content="${IMAGE}" />`,
    `<meta property="og:image:alt" content="${esc(IMAGE_ALT)}" />`,
    `<meta name="twitter:card" content="summary_large_image" />`,
    `<meta name="twitter:title" content="${esc(p.title)}" />`,
    `<meta name="twitter:description" content="${esc(p.description)}" />`,
    `<meta name="twitter:image" content="${IMAGE}" />`,
    `<script type="application/ld+json">${ld}</script>`,
  ].join("\n    ");
}

function llms(docs: Doc[]): string {
  return [
    "# r1os",
    "",
    `> ${HOME_DESCRIPTION}`,
    "",
    "r1os is a custom ROM for the Rabbit R1: its own Android 15 system image, built from AOSP, flashed in place of rabbitOS, with Rabbit's kernel and vendor kept as the hardware layer. Its shell is made for the R1's wheel, side button, mic, speaker and rotating camera. You talk to agents that are the unmodified Claude Code and Codex CLIs, sandboxed on the device under your own Claude or ChatGPT plan; they answer, remember, run routines, use Android apps for you and build small apps for the R1. It is open source under the MIT licence and independent of Rabbit Inc., Anthropic, OpenAI and Google.",
    "",
    `- Site: ${SITE}/`,
    `- Source: ${REPO}`,
    `- Releases: ${REPO}/releases`,
    "",
    "## Docs",
    "",
    ...docs.map((d) => `- [${d.title}](${SITE}/docs/${d.slug}.md): ${d.description}`),
    "",
    "## Optional",
    "",
    `- [Everything in one file](${SITE}/llms-full.txt): every docs page above, in order`,
    `- [Agent skill](${SITE}/skills/r1os/SKILL.md): context for coding agents working on r1os`,
    "",
  ].join("\n");
}

function write(path: string, text: string) {
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, text);
}

export function seo(): Plugin {
  let out = "";
  return {
    name: "r1os-seo",
    apply: "build",
    configResolved(config) {
      out = join(config.root, config.build.outDir);
    },
    closeBundle() {
      const shell = readFileSync(join(out, "index.html"), "utf8");
      if (!/<!--seo-->[\s\S]*<!--\/seo-->/.test(shell) || !shell.includes("<!--prerender-->")) throw new Error("index.html lost its <!--seo--> or <!--prerender--> marks");
      const docs = readDocs();
      const all = pages(docs);
      for (const p of all) {
        const html = shell
          .replace(/<!--seo-->[\s\S]*<!--\/seo-->/, () => head(p))
          .replace("<!--prerender-->", () => `<div class="prerender">\n${p.html}\n</div>`);
        write(join(out, p.path, "index.html"), html);
      }
      // The introduction at its slug too, for old links: the same page, with /docs as its canonical address.
      write(join(out, "docs/introduction/index.html"), readFileSync(join(out, "docs/index.html"), "utf8"));
      for (const d of docs) write(join(out, "docs", `${d.slug}.md`), `# ${d.title}\n\n> ${d.description}\n\n${d.body.replace(/^\s*# .*\n+/, "")}`);
      write(join(out, "llms.txt"), llms(docs));
      write(join(out, "llms-full.txt"), [llms(docs), ...docs.map((d) => `\n---\n\n<!-- ${SITE}${docPath(d.slug)} -->\n\n${d.body}`)].join("\n"));
      write(
        join(out, "sitemap.xml"),
        `<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n${all
          .map((p) => `  <url><loc>${SITE}${p.path}</loc><priority>${p.path === "/" ? "1.0" : p.path === `/docs/${FAQ_SLUG}` || p.path === "/docs" ? "0.9" : "0.7"}</priority></url>`)
          .join("\n")}\n</urlset>\n`,
      );
      write(join(out, "robots.txt"), `# Search engines and AI crawlers are welcome.\nUser-agent: *\nAllow: /\n\nSitemap: ${SITE}/sitemap.xml\n`);
    },
  };
}
