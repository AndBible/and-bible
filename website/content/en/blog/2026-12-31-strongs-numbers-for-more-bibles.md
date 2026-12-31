---
title: "Strong's numbers for more Bibles: help us test"
date: '2026-12-31'
slug: strongs-numbers-for-more-bibles
summary: New add-ons bring Strong's numbers and morphological codes to Bibles that never had them. The first four, for Finnish, Czech and German Bibles, are ready for testing. How they were made, how to install them, and where to send feedback.
categories:
- New features
image: blog/2026/12/strongs-addons-testing.webp
image_alt: "Strong's numbers for more Bibles: AndBible's download page with the new add-ons, and a word's definition opened from a German Bible"
tags:
- news
- video
- documents
- new features
---

Tap a word in the King James Version, and AndBible shows you the Greek or Hebrew word behind
it. That works because the KJV has **Strong's numbers**: each word carries the number of the
original word in Strong's dictionary. Most Bibles in other languages have no such numbers.

We want to change that. We first wrote about this plan in April, in
[The Road Ahead – Q2/Q3 2026](/2026/04/11/the-road-ahead-q2-q3-2026/): numbers made with the help of AI, and
published as add-ons for Bibles that already exist. In October we still expected to return to it only in
2027. Now the plan is moving forward: the first four add-ons are ready for testing, and we would like
your help with them.

This short video shows how it works:

https://www.youtube.com/watch?v=lKHFvccAyvI

## What you can test

| Bible | Language |
|---|---|
| FinSTLK2017, Pyhä Raamattu (STLK 2017) | Finnish |
| FinRK, Raamattu Kansalle | Finnish |
| CzeCEP, Český ekumenický překlad | Czech |
| GerNeUe, Neue evangelistische Übersetzung (NeÜ) | German |

Each add-on covers the whole Bible. It contains **only the numbers, not the Bible text**: you
install the Bible as before, and the add-on adds the numbers to it. After that the Bible works
like any other Bible with Strong's numbers. You can tap a word to read its definition, find every
verse that uses the same original word, and see the grammatical form (morphology) of the word.

<div class="gallery gallery--narrow" markdown>

![John 1 in the German NeÜ with a Strong's number after each word that has one](/media/blog/2026/12/strongs-addons-numbers.webp)

![The word "Wort" tapped in John 1:1, with the definition of the Greek word logos below](/media/blog/2026/12/strongs-addons-definition.webp)

</div>

## How the numbers were made

Adding numbers to a whole Bible by hand takes years. We used AI for it, in several steps that
check each other:

1. **Matching with the original text.** An AI model goes through the Bible verse by verse, and
   matches its words with the words of the Hebrew or Greek text. The numbers and the
   grammatical codes come from published, openly licensed source texts. The AI only decides
   which word belongs to which.
2. **A second, independent matching.** Another run matches the same verse with the King James
   Version, which already has Strong's numbers. It does not see the result of the first run.
3. **Settling the differences.** Where the two disagree, a third run looks at both and decides.
   What stays unclear is marked as uncertain: AndBible shows a question mark after such a number.
4. **Spot checks.** Separate AI judges went through randomly drawn verses word by word and
   compared each number with the original text. We hid errors in those verses on purpose, to see
   whether the judges find them.

In those checks of the FinRK, CzeCEP and NeÜ add-ons, at most about 2 numbers in 1,000 were clearly
wrong. Fewer than 10 in 1,000 were missing; in poetry, such as the Psalms, the gaps are more common.

That is promising, but it is AI checking AI. **No expert in Greek or Hebrew has reviewed the
numbers yet.** Please do not rely on a single number alone, and tell us when one looks wrong.

## How to install

You need **AndBible 6.0.1302 or newer**. The add-ons are in a separate test repository, which you
add once:

1. Open the menu (☰) and tap **Download Documents**.
2. Tap **⋮** at the top right and choose **Custom repositories**.
3. Tap **+** and paste this address into *Repository URL*:

    `https://andbible.github.io/data/andbible/internal-test/manifest.json`

4. When the name *AndBible Internal Test* appears, tap the check mark at the top, and go back.

<div class="gallery gallery--narrow" markdown>

![The menu of the download page with Custom repositories](/media/blog/2026/12/strongs-addons-menu.webp)

![The address of the test repository entered on the Custom repositories page](/media/blog/2026/12/strongs-addons-repository.webp)

</div>

Now find your Bible in the list. The row **Strong's numbers** is directly under it. To see only the
Bibles that have a test add-on, tap the filter icon, choose **AndBible Internal Test**, and set the
language to your own or to *All*.

Tap the download arrow of the Bible. The question that follows has **Also download Strong's numbers**
already checked. If you have the Bible, tap the arrow on the *Strong's numbers* row instead, and
update the Bible if an update is offered.

<div class="gallery" markdown>

![The filter of the download page with AndBible Internal Test selected](/media/blog/2026/12/strongs-addons-filter.webp)

![Four Bibles on the download page, each with a Strong's numbers row under it](/media/blog/2026/12/strongs-addons-list.webp)

![The download question with Also download Strong's numbers checked](/media/blog/2026/12/strongs-addons-download.webp)

</div>

You also need Strong's Greek and Hebrew **dictionaries** for the definitions, if you do not have them
yet: *StrongsGreek* and *StrongsHebrew* on the same download page. They are now available **in Finnish**
too, as a first beta version translated with AI: *StrongsGreekFi* and *StrongsHebrewFi*.

Then open the Bible and tap the **Strong's numbers** button in the toolbar (the Greek or Hebrew letters).
The first tap underlines the words that have a number, and the second shows the numbers in the text.
The user guide tells more: [Strong's numbers as an add-on](/docs/documents/#strongs-add-ons).

## Tell us what you find

- **Wrong or missing numbers:** please write to
  [the feedback issue on GitHub](https://github.com/AndBible/and-bible/issues/FEEDBACK_ISSUE). Tell us the Bible,
  the verse and the word, and the right number if you know it. This is the best place, because
  nothing gets lost there.
- **Which Bible should be next?** Suggest a Bible that you would like to have Strong's numbers and
  morphological codes for in [issue #4391](https://github.com/AndBible/and-bible/issues/4391). The NeÜ was
  requested there.
- **Discussion:** you are welcome to talk about the add-ons on [Telegram](https://t.me/andbible) and
  [Matrix](https://matrix.to/#/#andbible:matrix.org) too.

You do not need to know Greek or Hebrew to help. If you read one of these Bibles, simply use it
with the numbers on, and tell us when something looks odd. If you do know the languages, your eyes
are especially valuable.

Thank you for testing!
