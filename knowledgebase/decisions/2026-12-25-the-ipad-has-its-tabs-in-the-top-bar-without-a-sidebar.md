---
title: "The iPad has its tabs in the top bar, without a sidebar"
date: 2026-12-25
status: accepted
---

# The iPad has its tabs in the top bar, without a sidebar

`ContentView` uses `.tabViewStyle(.tabBarOnly)`: on an iPad the four tabs always stand in the middle of the top row, and
the buttons of the shelf are shared between its ends. A narrow window has its tabs at the bottom, like the iPhone.

The earlier `.sidebarAdaptable` style failed in two ways (QA 2026-12-23 and 2026-12-24):

- the width of the sidebar is fixed by the system, and at accessibility text sizes it broke the names of the tabs by letters;
- its button took room in the top row in portrait. In Russian "Активность" went behind an arrow; in Polish the tabs covered the
  button of the built-in library, and a tap on it opened another tab.

Alternative considered: keep the sidebar and move the buttons of the shelf elsewhere. Four tabs fit into one row in every
interface language, so the sidebar adds a second way to the same places and costs the room the shelf needs.
