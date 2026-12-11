# Infitax Browser (Rust + Android)

A fast, privacy-first Android browser powered by a **Rust native core** (`infitax_core` via `cargo-ndk` + JNI) and a **Material 3 Kotlin** UI.

## Features
- **Rust Native Engine (`rust_core`)**:
  - Zero-allocation ad, tracker & malware domain blocker (`shouldInterceptRequest`)
  - Automatic tracking-parameter stripper (`utm_*`, `fbclid`, `gclid`, etc.)
  - Smart omnibox URL/search resolver with HTTPS-Only enforcement
  - Fast fuzzy scorer for bookmarks & history autocomplete
  - Live shield statistics over JNI
- **Modern Browser UI**:
  - Multi-tab manager & Incognito (Private) tabs
  - Reader Mode, Force Dark Web, Desktop Site toggle
  - Find in Page, Swipe-to-Refresh, Download Manager
  - Bookmarks, History, Clear Browsing Data, Search Engine switcher

## Cloud Build (GitHub Actions -> `infitax-browser.apk`)
1. Push this repository to GitHub (e.g., `Smcorner/infitax-browser`).
2. Open the **Actions** tab and run **Build Infitax Browser APK** (or push to `main`).
3. Download **`infitax-browser.apk`** directly from the Workflow Artifacts or the GitHub Release!

## Developer tools (menu > Developer tools)
- **View source** (fresh network fetch) and **Rendered DOM** (live HTML after JavaScript)
- **Console**: captures `console.*` and page errors, plus a prompt to run JavaScript
- **Network inspector**: every request with status, size, time, type and request headers, with a filter box and JSON export
- **Inspect element**: tap anything on the page for selector, size, attributes, computed styles and HTML
- **Page info and headers**, **Storage and cookies**, **Clear site storage**
- **Scrape this page**: links, images, headings, text, tables (CSV), meta tags, mailto/tel links, resources, or any `selector@attribute`
- **Structured data**: JSON-LD, microdata, OpenGraph, Twitter cards, canonical and hreflang
- **Save page**: source, rendered DOM, or a web archive (.mht) with assets
- **Download full site (ZIP)**: same-site crawler that respects robots.txt, saves assets, rewrites links for offline use, and can export structured data for every page
- **User agent** presets and custom, **JavaScript on/off**
- **Remote debugging**: turn on, connect USB, open `chrome://inspect` on a PC for the full Chrome DevTools
- **In-page DevTools (Eruda)**: loads Eruda from jsDelivr for an on-device DevTools panel

Exports use the system file picker, so no storage permission is needed.
