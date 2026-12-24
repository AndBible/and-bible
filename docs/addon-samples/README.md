# Add-on samples

Small, complete add-on modules for testing and as templates (author guide: [`../addon-modules.md`](../addon-modules.md)):

- `collection-sample/` (`MannaSample`): a bookmark collection. Two labels, "Comfort" (6 verses, one note) and
  "John study" (a StudyPad: a text entry, 4 verses, a paragraph break), 10 Bible bookmarks from John and the Psalms.
  The collection file is `modules/genbook/rawgenbook/mannasample/and-bible/manna.sqlite3`; rebuild it with
  `python3 docs/addon-samples/make_collection_sample.py` (it reads the latest Room schema export).
- `prompt-sample/` (`PromptSample`): an AI prompt pack with two prompts.
- `strongs-bible-sample/` (`MiniBibleSample`) and `strongs-sample/` (`MiniBibleSampleStrongs`): an invented mini Bible (22
  verses in Genesis 1, 5 in John 1) and the add-on that gives it Strong's numbers. The numbers show the format, they are not
  a real alignment. Rebuild both with `python3 docs/addon-samples/make_strongs_sample.py` (it reads the fixtures of the format,
  [`../strongs-addon-format.md`](../strongs-addon-format.md)). The first released build that uses such an add-on is 1298, so
  write `AndBibleMinimumVersion=1298` in your own. The sample says 1297, because development builds with the feature still
  have that number, and a build ignores a module that needs a newer one.

`build.sh [dir]` builds `repo/mods.d.tar.gz` and `repo/packages/*.zip`: a SWORD repository layout. Serve it over
HTTPS and add it under *Download documents -> Custom repositories* (the app refuses plain HTTP), or install a
package zip directly with *Install from zip*.

`SampleModulesTest` (`:sharedLogic` jvmTest) loads the samples through the add-on scanner, the collection importer,
the prompt CSV parser and the reader of Strong's numbers and asserts their contents, so the samples cannot rot unnoticed.

To test an update, raise `Version` in the conf and change a verse, rebuild, and re-install.
