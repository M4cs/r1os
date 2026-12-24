// What search engines and AI answers read about the site: its address, each page's title and description, and the
// words people search for r1os by. The build's prerender (web/seo.ts) writes these into each page's HTML; the pages set
// the same title and description as you move between them, so both agree. Nothing here touches the DOM.

/** The site's address, without a trailing slash. */
export const SITE = "https://r1os.maxbridgland.com";

export const HOME_TITLE = "r1os: custom OS and ROM for the Rabbit R1, open source";
export const HOME_DESCRIPTION =
  "r1os is an open-source custom OS (custom ROM) for the Rabbit R1. It replaces rabbitOS with Android 15, Claude Code and Codex built in, agents that build apps, and your Android apps.";

/** A docs page's title, as a tab and a search result show it: the R1 named once. */
export const docTitle = (title: string) => (title.includes("Rabbit R1") ? `${title} · r1os` : `${title} · r1os, custom OS for the Rabbit R1`);

/** A docs page's address: the introduction is the docs' front page. */
export const docPath = (slug: string) => (slug === "introduction" ? "/docs" : `/docs/${slug}`);
