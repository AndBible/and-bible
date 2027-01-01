# Knowledge graph pages as JSON

The pages of a Bible knowledge graph module are made in Kotlin (`KgPage` in
[KgModels.kt](../sharedLogic/src/commonMain/kotlin/net/bible/sharedlogic/knowledgegraph/KgModels.kt)) and handed to their
renderer as JSON. This document describes that JSON, so that a page can be rendered without reading the Kotlin code.

Example files, one for each case, are in
[app/bibleview-js/src/\_\_tests\_\_/data/knowledge-graph/](../app/bibleview-js/src/__tests__/data/knowledge-graph/). They are made
from an invented test graph. `KgPageJsonTest` checks that they are what the code gives, and rewrites them when it is run with the
environment variable `KG_PAGES_UPDATE=1`:

```bash
KG_PAGES_UPDATE=1 ./gradlew :sharedLogic:jvmTest --tests "net.bible.sharedlogic.knowledgegraph.KgPageJsonTest"
```

## General rules

- Every property described here is always there. One without a value is `null`, `[]` or `{}`.
- The order of every list is the order to show it in. The same data always gives the same JSON.
- All texts are plain text from a file that anyone can have made. Never insert them as HTML.
- Each text is in the user's language when there is one, else in English. For `zh-Hant-TW` it is that of the installed language
  module for `zh-Hant-TW`, else of that for `zh-Hant`, else of that for `zh`; then what the graph itself has in the same order, then in
  `en`. A name with none of them is the entity's key. So one page can have texts in several languages.
- Words of the data (`type`, `kind`, `role`, `certainty`, keys of facts, section ids) are not texts for the user: the renderer has
  a translated label for those it knows. What to do with others is said below.
- Verses are in the KJVA versification (`first`, `last`, `osis`): links must name it, so that the app converts them when it opens a
  Bible with another one. Only `name`, the text to show, is in the numbers of the window's Bible and the app's book names. A verse that
  this Bible does not have is shown with its KJVA numbers.

## Page keys

A page is asked for by its key, a string. Links between pages are made from the values in the JSON:

| Key | Page | Made from |
|---|---|---|
| `entity/<key>` | an entity | `key` of a `ref`: `entity/person:abraham`. The key can contain any characters, also `/` |
| `verse/<first>-<last>` | verses | `first` and `last` of a `verses` object: `verse/1022001-1022019`; for one verse both are the same |
| `no-verses` | the page that says that there is nothing for a selection | a selection of verses without a counterpart in KJVA, such as the title of a psalm, which has no numbers for `verse/` |
| `choice/<verse>/<strong>` | what a word of a verse can mean | a verse number and a Strong's number: `choice/1022003/H85` |
| `word/<strong>` | what is linked to a word of the original language | a Strong's number: `word/G5485` |
| `start` | the start page | |
| `tree/<key>` | a family tree | `key` of a `ref`: `tree/person:abraham` |
| `map/entity/<key>`, `map/verse/<first>-<last>` | a map | as `entity/` and `verse/` above: `map/entity/place:ur`, `map/verse/44013001-44013052` |
| `timeline/all`, `timeline/entity/<key>` | a timeline, of everything or of one entity | as above. With `@<key>` after it, it opens at that entity: `timeline/all@event:binding-of-isaac`. In the key after `entity/`, and only there, `%` is written `%25` and then `@` is written `%40` |

The links to trees, maps and timelines are in `views` of the pages, with their keys ready: see [Links to views](#links-to-views).

There is no page that lists the entities of a type, such as all people. That list comes from the search (`KnowledgeGraph.search`) with that type
and an empty query; its rows are refs, as in `ref` below.

## Pages

The property `type` tells which page it is.

| `type` | Properties besides `type` | Examples |
|---|---|---|
| `entity` | see below | [person][person], [person with a long list][long], [person with a note on a section][note], [group][group], [being][being], [place][place], [event][event], [journey][journey], [theme][theme], [thing][thing] |
| `verses` | `verses`, `sections`, `sources`, `views` | [verses][verses] |
| `no-verses` | none | [no-verses][no-verses] |
| `choice` | `verses` (the verse of the word), `strong` (its number), `referring` (the word only refers to the candidates, as a pronoun or a verb does, and is not their name), `sections`, `sources` | [choice][choice] |
| `word` | `strong`, `sections`, `sources` | [word][word] |
| `start` | `types`, `sections`, `sources`, `views` | [start][start] |
| `tree` | see [The family tree](#the-family-tree) | [tree][tree] |
| `map` | see [The map](#the-map) | [place][map], [journey with legs][map-of-journey], [verses][map-of-verses] |
| `timeline` | see [The timeline](#the-timeline) | [all events][timeline], [person][timeline-of-person] |
| `not-found` | `key` | [not-found][not-found] |
| `unavailable` | `key` | [unavailable][unavailable] |

- `not-found`: the installed graph has nothing for this page. `unavailable`: there is no graph that can be read; the page can come back
  when the module is installed again. `key` is the page key that was asked for.
- A `verses` page with nothing to show has empty `sections`. That is not an error: say that there is nothing.
- `no-verses`: the same message, for a selection that the graph has no verse numbers for. There is no range to name on the page.
- `types` of the start page: `{"type", "count"}` for each entity type that the graph has, in alphabetical order of `type`.

### The entity page

| Property | Content |
|---|---|
| `key` | the entity's stable key, such as `person:abraham` |
| `entityType` | `being`, `event`, `group`, `person`, `place`, `theme` or `thing`. No others occur |
| `name` | the display name |
| `originalNames` | names in Hebrew (`he`), Aramaic (`arc`) and Greek (`grc`): primary names, then aliases, then titles |
| `aliases` | other names, then titles, all in one language |
| `summary` | one line, or null |
| `description` | a few sentences, or null |
| `facts` | see below |
| `themePaths` | for a theme: the ways to it from the top of the theme tree. Each is a list of refs from the widest theme to the one directly above this theme, which itself is not in it. A theme can have several ways; at most 10 are given. Empty for a theme at the top and for other types |
| `mentionBooks` | the books of the section `mentions`, see [Long sections](#long-sections) |
| `sections` | see [Sections](#sections) |
| `sources` | see [Sources](#sources) |
| `views` | see [Links to views](#links-to-views) |

A name in `originalNames` and `aliases`:

| Property | Content |
|---|---|
| `name` | the name |
| `lang` | its language, a BCP 47 tag. Take the font and the direction of the text from it |
| `kind` | `primary` (only in `originalNames`), `alias` or `title` |
| `strong` | the Strong's number of this form of the name, or null |

A fact:

| Property | Content |
|---|---|
| `key` | what it is about, such as `role`, `tribe`, `age-at-death`. Leave out a fact whose key has no label |
| `value` | text in the user's language or English, or a number or word without a language |
| `certainty` | see [Certainty](#certainty) |
| `alternatives` | values that others give. They belong to the key: when it has several facts, each has the same list. Show them once, as a note |

Several facts can have the same key. They follow each other.

### Links to views

`views` of the pages `entity`, `verses` and `start` has the views that have something to show, and is `[]` when none has:

| Property | Content |
|---|---|
| `kind` | `tree`, `map` or `timeline`. Leave out others |
| `key` | the key of the page to open |
| `label` | `chapter` for the map of the whole chapter that the verses of the page are in, else null |

- `tree`: on a person with a parent, partner, child, sibling or an ancestor.
- `map`: on a person, place or event, and on verses, when one of the places of the map has a position. The map of the chapter is there
  only when the verses are a part of one chapter.
- `timeline`: on a person or place with events in time (a person's birth and death count), on an event with a place in time, where it is the
  timeline of everything opened at that event, and on the start page.

### The family tree

The page has two generations above the person in the middle and one below. `KnowledgeGraph.tree` gives the same page with others, and with
the siblings (in BibleView, `kgTree` of `composables/android.ts`).

| Property | Content |
|---|---|
| `focus` | a ref: the one in the middle |
| `people` | everyone in the tree, once: `{"ref", "gender"}`, `gender` being `m`, `f` or null. First `focus`, then the parents, their parents and so on, far ancestors, partners, siblings, children in the order of birth, their children, and last the other parents of all those descendants. At most 500 |
| `links` | the lines, see below. Both ends are always in `people` |
| `notes` | remarks about the relations in the tree and readings that are not adopted, as texts to show below it. A reading that is not adopted is never a line |
| `kin` | relatives who are not in the tree: items as in the section `family.kin`, with `role` `descendant` for a descendant with unknown generations between, otherwise as there |
| `up`, `down` | how many generations of ancestors and descendants were asked for |
| `moreUp`, `moreDown` | there is a further generation, so asking for one more makes sense |
| `hasSiblings` | `focus` has brothers or sisters, whether they are in the tree now or not |
| `sources` | see [Sources](#sources) |

A link:

| Property | Content |
|---|---|
| `from`, `to` | keys of two entities |
| `kind` | `parent`: `to` is the father or mother of `from`. `partner`. `ancestor`: `to` is an ancestor of `from`, and the generations between are not known. `sibling`: `from` is `focus`. There only when siblings were asked for |
| `role` | as in `family.father`, `family.partners` and `family.siblings`: null, `legal`, `concubine`, `half-sibling` or any other text |
| `seq` | of a `parent` link: the place of the child among the children of `to`, or null when it is not known. In other links null |
| `certainty` | see [Certainty](#certainty) |

- A family is no tree. A partner can be a relative too, and then has several links; a child can have two parents who are no partners of each
  other, and more than two parents (`legal`). In faulty data someone can be his own ancestor: follow nobody twice.
- All parent and partner relations between people who are in the tree are there, also those that nobody was followed by.
- Somebody without relatives has no `links`: say that there is nothing to draw.

### The map

| Property | Content |
|---|---|
| `scope` | a ref: the entity whose places these are. Null for a map of verses |
| `verses` | the verses whose places these are, see [Sections](#sections). Null for a map of an entity |
| `title` | the name of either |
| `markers` | the places with a position, by name. At most 1,000 |
| `routes` | journeys, in the order of time |
| `notLocated` | refs of the places without a position, by name |
| `sources` | see [Sources](#sources) |

Whose places they are: a place has itself; an event where it happens, its parts included; anyone else the places of their life and those of the events
with them; verses the places that they mention and those of the events that are told there (not of events that are only referred to).
Without any marker, say that there is nothing to draw.

A marker:

| Property | Content |
|---|---|
| `ref` | the place |
| `lat`, `lon`, `score`, `label` | the most likely position: decimal degrees (WGS 84), from 0 to 1000 how likely it is, and its name or null. These are numbers, not strings as in `locations` |
| `hollow` | draw it as doubtful: the position is uncertain or its `score` is less than 500, or it is uncertain that the place belongs to this map |
| `certainty` | the weaker one of the certainty of the position and that of why the place is on this map |
| `positionUncertain`, `placeUncertain` | the two doubts that make a marker `hollow`, each for itself: of where the place was (also a `score` less than 500), and of whether it belongs to this map. Say in words the one that is true, or both |
| `candidates` | the other positions that have been proposed, the most likely first, at most 20: `lat`, `lon`, `score`, `label` |

A route:

| Property | Content |
|---|---|
| `event` | a ref: the journey |
| `certainty` | of why the journey is on this map: that the person was on it, or that the verses tell of it. `stated` on the map of the journey itself |
| `legs` | at least one, in the order of travel |

A leg:

| Property | Content |
|---|---|
| `event` | a ref: the part of the journey that this leg is. Null when the journey has no parts; then it has one leg |
| `certainty` | the weaker one of two: that the leg is a part of the journey, and that it belongs on this map. The latter is the `certainty` of the route, or that of a surer reason of the leg itself or of a part of the journey that it belongs to (the person was surely on this leg, but only perhaps on the whole journey). Such a reason does not make it a surer part of the journey |
| `stops` | at least two, in the order of travel: `place`, the key of an entity; `role`, `origin`, `waypoint`, `destination`, another text or null; `uncertain`, true when it is uncertain that the journey went there. It says nothing of the `certainty` of the leg |

- A place can be there several times. It has a position when a marker has the same key; otherwise it is in `notLocated`.
- All legs together have at most 1,000 stops, and a graph with very many ways from journeys to their parts is not looked through to the end. What is
  beyond that has no lines, but its places have markers.
- Draw a leg whose `certainty` is `uncertain` with a broken line, and show the text of the certainty ([Certainty](#certainty)) where the leg or the route
  is named: the line alone does not say it. Where only a stop is `uncertain`, the same goes for the lines to and from that stop. Do not take the doubt
  from the markers: a place can be certain here for another reason, such as that the person lived there, while the journey is not.
- A part that several journeys of the same map share is a leg of each of them, with the `certainty` that it has there. The markers of its places have
  that of the surest way in which the places belong on this map, and can be surer than all of these legs. In one journey a part is a leg only once: where it comes first, with the certainty
  of the surest way in which it is a part.
- A graph can have places but no routes. Then the places of a journey are there without lines.

### The timeline

| Property | Content |
|---|---|
| `scope` | a ref: the entity whose events these are. Null for all events |
| `chronology` | the system that the years come from: show it once, as what all years are estimates of. Null when no item has a year |
| `total` | how many items there are in all |
| `offset` | the position of the first of `items` among them. It is greater than 0 when the page was opened at an entity far from the beginning |
| `items` | 100 items at most |
| `anchor` | the key of the entity that the page is opened at, or null when it was asked for none or that one is not in this timeline |
| `sources` | see [Sources](#sources), of all items |

An item:

| Property | Content |
|---|---|
| `ref` | the event; for a birth or death the person |
| `kind` | `event`, `birth` or `death`. The last two only in the timeline of that person |
| `sort` | the position in time, by which the items are in order. It is no year and not for showing |
| `yearFrom`, `yearTo` | astronomical years as in [Values](#values), but numbers. Both are null when the graph gives no year: show none then |
| `timeCertainty` | how sure the years are, or without years the position in time. See [Certainty](#certainty) |
| `partCertainty` | how sure it is that `scope` has a part in the event, or for a place that the event happened there. `stated` in the timeline of all events, for a birth and death, and for an event in its own timeline |
| `passage` | where the Bible first tells of the event: verses, or null |
| `book`, `bookName` | the OSIS id of the book of `passage`, and its full name, for a heading; null without `passage` |

- The two certainties are about different things, so mark each where it belongs: a doubt of the time beside the year, one of the part beside the
  event. An uncertain time never makes the event itself doubtful. Say what is doubtful where "uncertain" alone would not tell.
- An item with an uncertain time and no year has an estimated position. That is a doubt of its time too.

The items before and after those of the page are asked for with the page key, an offset and a limit (`KnowledgeGraph.timelineRows`, whose answer
`timelineToJson()` writes; in BibleView, `kgTimelineRows` of `composables/android.ts`, which gets at most 500 items in one call). Offset 0
is the first of all items. The answer is empty beyond the end, and also when the file cannot be read: an empty answer ends the list, even when there
are fewer items than `total`.

## Sections

`sections` has only sections with something in them. Each is:

| Property | Content |
|---|---|
| `id` | which section it is, see the tables below |
| `items` | the first rows, at most 10 |
| `total` | how many rows there are in all |
| `notes` | other readings that belong to the section as a whole, see [Notes](#notes) |
| `otherYears` | years that the data does not adopt, see [Other years](#other-years). Only the section `time` has them; `[]` in all others |

`items` can be empty while `notes` or `otherYears` is not. Then `total` is 0 and those are all there is to show.

A row (an item):

| Property | Content |
|---|---|
| `ref` | the entity of the row, or null: `key`, `type` (as `entityType` above), `name`, and `summary` (one line, or null) |
| `verses` | the verses of the row, or null: `first` and `last`, both included, as `book * 1000000 + chapter * 1000 + verse`; `osis`, `Gen.22.3` or `Gen.22.1-Gen.22.19`; and `name`, the text to show, such as `Gen 22:1-19` |
| `label` | other text of the row, or null |
| `role` | what the row is to the page, or null |
| `certainty` | see [Certainty](#certainty) |
| `note` | remarks and other readings, or null, see [Notes](#notes) |
| `extra` | more values as strings, by name |

The tables say what the properties hold in each section. Those that are not mentioned are null or empty; `certainty` and `note` can have a value
anywhere. "Relation role" is a word that the data gives to the relation. It can be null and it can be any text: show one without a label as it is.

### Sections of the entity page

In the order of the page. "E" is the entity of the page.

| `id` | Rows | `role` | Other properties |
|---|---|---|---|
| `family.father` | fathers of E | relation role: null, `legal`, `adoptive`, `step` | `ref` |
| `family.mother` | mothers of E | as above | `ref` |
| `family.partners` | wives, husbands and other partners | relation role: null, `concubine`, `betrothed`. See [Roles of symmetric relations](#roles-of-symmetric-relations) | `ref` |
| `family.children` | children of E, in the order of birth as far as it is known | relation role: what E is to the child, as in `family.father` | `ref` |
| `family.siblings` | brothers and sisters: those the data states, and those with a common parent by birth. Parents that are `same-as` each other count as one person, also when such a parent is the only common one; the row is then no more certain than that they are the same. An adoptive, legal or step parent makes no siblings. Entities that are the same as E (`same-as`), and derived ones that are also a parent or child of E, are left out | `half-sibling`; null for a full sibling and when it is not known. | `ref` |
| `family.kin` | other relatives | `ancestor`: the row's entity is an ancestor of E; `descendant`: it is a descendant of E; otherwise a relative of an unstated degree, with the relation role or null. See [Roles of symmetric relations](#roles-of-symmetric-relations) | `ref` |
| `sameAs` | entities that are, or may be, the same as E under another name | `same-as`, `possibly-same-as` | `ref` |
| `memberOf` | groups that E belongs to | | `ref` |
| `members` | members of E | | `ref` |
| `places` | places of E's life | `born-in`, `lived-in`, `died-in` | `ref` (the place) |
| `people` | people of the place E | `born-in`, `lived-in`, `died-in` | `ref` (the person) |
| `partOf` | the wholes (places or events) that E is a part of | | `ref` |
| `parts` | the parts of E, in their order | | `ref` |
| `events` | events with E, in the order of time | relation role: that of E in the event (`offerer`), or for a place that of the place on a journey (`origin`) | `ref` (the event), `verses`: where the event is told, or null |
| `participants` | who and what takes part in the event E | relation role: free text such as `offerer` | `ref` |
| `location` | where the event E happens. Several rows can be a route, in the order of travel; a place can be there twice | relation role: null, `origin`, `waypoint`, `destination` | `ref` (the place) |
| `before` | what is earlier than the event E: the events that the data names, or else the nearest in time, whatever the gap | | `ref` (the event) |
| `after` | what is later than it, in the same way | | `ref` (the event) |
| `time` | estimated years | `birth`, `event`, `death`: what the years are of | `extra`: `yearFrom`, `yearTo`, and `chronology` when the row or the graph names one. See also [Other years](#other-years) |
| `themes` | themes of E | | `ref` (the theme) |
| `broader` | themes directly above the theme E | | `ref` |
| `narrower` | themes directly below it | | `ref` |
| `related` | related themes; for a place, places near it | `near` for a place; null for a theme | `ref` |
| `contrast` | contrasting themes | | `ref` |
| `words` | words of the original languages linked to E | | `label`: the Strong's number, `G5485` |
| `tagged` | what has the theme E | | `ref` |
| `passages.primary` | passages that tell of the event E, or are centrally about E. This and the next two sections are most often on events and themes, but an entity of any type can have them | | `verses` |
| `passages.secondary` | passages in which E is present but not central | | `verses` |
| `passages.reference` | later passages that refer back to E | | `verses` |
| `locations` | possible positions of the place E, the most likely first | | `label`: the name of the position, or null; `extra`: `lat`, `lon`, `score` |
| `mentions` | verses that mention E, in the order of the Bible | null: the verse names E; `referred`: it only refers to E, for example with a pronoun. `certainty` is that of the names when there are any | `verses` (one verse) |

#### Roles of symmetric relations

The relation role in `family.partners`, and that of a relative in `family.kin`, describes the relationship and not the person in the row. It is
the same from both sides: when a woman is a man's concubine, his page has her with the role `concubine`, and her page has him with the
role `concubine` too. So a label must name the relationship ("concubinage", "betrothal") or be neutral, and never call the person in the row by
it. In `family.partners`, null means husband and wife; `wife` and `husband` do not occur as roles.

#### Values

- `yearFrom` and `yearTo` are whole numbers in astronomical years: 1 is AD 1, 0 is 1 BC, -1 is 2 BC. A single year has both equal. Show
  them as estimates and name the `chronology`, the system that they come from.
- `lat` and `lon` are decimal degrees (WGS 84). `score` is a whole number from 0 to 1000, higher is more likely. All three are strings for
  `Number()`.
- `before` and `after` can be years away from the event, and the JSON does not tell whether the data names them or they are only the nearest in
  time. So their labels must be neutral, "earlier" and "later", and not say "directly before" or "next".

#### Other years

`otherYears` of the section `time` has the estimates that others give and the graph does not adopt, at most 50 for each `role`:

```json
"otherYears": [{"role": "event", "yearFrom": -80, "yearTo": -80, "chronology": "almanac-count"}]
```

| Property | Content |
|---|---|
| `role` | `birth`, `event`, `death`: as `role` of the rows |
| `yearFrom`, `yearTo` | astronomical years as in the rows, but numbers and not strings |
| `chronology` | the system that the years come from, or null when the data does not name it. It is not that of the rows then |

- Show them as a remark beside the rows with the same `role`, with their own years and chronology, and never as the years of the page.
- There can be some for a `role` that has no row, and the section can have no rows at all: the graph then adopts no years. Show the
  remark alone, still as what others say.
- They are in the order of `birth`, `event`, `death`, then by year. They do not count in `total`, and `KnowledgeGraph.rows` does not give them.

### Sections of the other pages

| Page | `id` | Rows | `role` | Other properties |
|---|---|---|---|---|
| `verses` | `named` | what the verses name | | `ref` |
| `verses` | `referred` | what they refer to without naming it | | `ref` |
| `verses` | `events` | events told or referred to there, in the order of time | `primary`, `secondary`, `reference`: as the `passages` sections above | `ref`, `verses`: the passage, which can be longer than the verses of the page |
| `verses` | `themes` | themes, the central ones first | as above | as above |
| `verses` | `others` | other entities with a passage there. They can be in `named` or `referred` too | as above | as above |
| `choice` | `candidates` | what the word can mean. There can be only one | | `ref`; `verses`: the first verse of the Bible that names the entity, or null; `extra`: `mentions`, the number of verses that mention it |
| `word` | `entities` | what is linked to the word, normally themes | | `ref` |
| `start` | `themes` | the themes at the top of the theme tree | | `ref` |

The rows of `named` and `referred` are in the order of the entities' keys, with all types in one list, and the page has only the first 10. A renderer
that groups them by type must fetch the rest first (see [Long sections](#long-sections)), or groups and their counts are wrong.

A renderer leaves out a section whose id it does not know.

## Long sections

A page has at most 10 rows of a section. When `total` is greater than the number of `items`, the others are asked for with the page key, the id
of the section, an offset and a limit (`KnowledgeGraph.rows`, whose answer `List<KgItem>.toJson()` writes;
in BibleView, `kgRows` of `composables/android.ts`, which gets at most 500 rows in one call). The answer is a JSON list of items of the same form. Offset 0 is the first row
of the section, so the rows after those on the page start at offset `items.length`. The answer is empty beyond the end, and also when the file cannot be read: an empty answer ends the
list, even when there are fewer rows than `total`.

`mentions` can have thousands of rows. `mentionBooks` divides them by Bible book, in the same order:

```json
"mentionBooks": [{"book": "Gen", "count": 11, "offset": 0, "name": "Gen"}, {"book": "Matt", "count": 2, "offset": 11, "name": "Mat"}]
```

`book` is an OSIS book id, `name` the short name of the book to show, `count` the number of its rows, and `offset` the offset of the first of them. The rows of Matthew here are those with
offset 11 and limit 2.

## Certainty

`certainty` is one of:

- `stated`: the Bible says it. Show the row plainly.
- `inferred`: not said in so many words but generally accepted. Show it plainly.
- `uncertain`: the best reading there is, but open to doubt. Mark it, with a word and not by colour alone.

It is about what the row says: that this is the father, that the verse names this person. Where several rows of the data make one row of the page, it is
the certainty of the strongest one that says the same as the row:

- In `events`, `themes` and `others` of a `verses` page: among the passages of the kind in `role`. An uncertain `primary` passage stays uncertain, also when
  the entity has a stated `secondary` passage there.
- In `named`, and in `mentions` when `role` is null: among the words that name the entity. A certain pronoun does not make an uncertain name certain.

On an entity page the certainty of a row in `events` is about the entity's part in the event, not about the passage in `verses`.

## Notes

Readings that the data does not adopt are never rows. Where the data has a text about one, it is a note (years have a form of their own, see [Other years](#other-years)):

- `note` of a row: remarks about the row itself first, then other readings of the same thing. Several are separated by line feeds (`\n`).
- `notes` of a section: other readings that belong to no single row of it. For example, a woman whom one source makes the mother of
  someone, while the graph follows another source, has that text in `notes` of `family.children`, and no row for the child. See
  [person-with-section-note.json][note].

A reading by which a brother or sister is only a relative, such as a cousin, is a note of the row in `family.siblings`, not of `family.kin`.

## Sources

`sources` names every source that the page has data from, also for rows that are not among the first 10. The licences require showing
them. A text of a language module counts as coming from the source of the text that it translates and from the module itself, which
is then the last of the sources.

| Property | Content |
|---|---|
| `key` | the key of the source in the graph; of a language module `module:` and its initials |
| `title` | its name; of a language module its `Description` |
| `licence` | the name of its licence; empty when a language module does not say it |
| `url` | an `http` or `https` address, or null; always null for a language module |
| `attribution` | the credit in the words that the source asks for; of a language module its `ShortCopyright`, else its `Copyright`, and empty when it has neither |

[person]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/person.json
[long]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/person-with-long-list.json
[note]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/person-with-section-note.json
[group]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/group.json
[being]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/being.json
[place]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/place.json
[event]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/event.json
[journey]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/journey.json
[theme]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/theme.json
[thing]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/thing.json
[verses]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/verses.json
[no-verses]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/no-verses.json
[choice]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/choice.json
[word]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/word.json
[start]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/start.json
[tree]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/tree.json
[map]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/map.json
[map-of-journey]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/map-of-journey.json
[map-of-verses]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/map-of-verses.json
[timeline]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/timeline.json
[timeline-of-person]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/timeline-of-person.json
[not-found]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/not-found.json
[unavailable]: ../app/bibleview-js/src/__tests__/data/knowledge-graph/unavailable.json
