# GIF sources for an offline open-source keyboard (2026-12-28)

Web research by one agent, not legal advice. **No source of modern film or TV reaction GIFs was found
that may be redistributed in bulk.**

## Recommendation, in order

1. **Users import their own GIFs** (folder, several files, Android share). The project distributes
   nothing. Open requests for it: HeliBoard #2423, FlorisBoard #2485.
2. **Default pack: Google Noto Animated Emoji**, CC BY 4.0 (credit, licence link, state changes). Its
   `api.json` lists 881 entries, 611 without skin tones, 237 of them smileys and emotions. A sample of 20
   WebP files at 512 px averaged 276 KB. Add-on: Microsoft Fluent Animated, MIT, 746 emoji folders.
3. **Classic film pack, cut by hand** from US films published through 1930 (1931 from 2027-01-01),
   Prelinger and NASA footage. Record source, year and basis per clip: Archive tags are not proof, later
   scores and restorations may be protected, and films can stay protected outside the US.
4. Hand-picked Wikimedia Commons files, licence checked one by one (few reactions there).

## Tenor

- New API keys stopped 2026-01-13; existing integrations were shut off 2026-06-30. Media links still
  loaded on 2026-12-28 (3 of 3). That is not permission: the API terms bar scraping, building
  databases and permanent copies. No reported enforcement over copies was found.
- `tiagozip/tenor` (Hugging Face) publishes metadata for about 15 million GIFs, no media, under a
  custom licence. Its author claims no copyright in the data, so it licenses no GIF.
- Archive Team saved Tenor (about 70.8 TB); the collection is access-restricted, no reuse licence found.

## Providers and datasets

- **GIPHY** and **KLIPY** prohibit storing media and building collections, whoever owns the API key, so
  `tools/gif_pipeline/make_pack.py` is not allowed by either. No open-source or non-profit terms found.
- **TGIF** (Tumblr): "approved non-commercial research purposes"; no permission from the GIFs' makers.
- **Discord links, GIFGIF, ReactionGIF, GifCities, Gfycat**: no licence for the GIFs found.
- **nekos.best** forbids bulk download.

## Hosted packs

They hold Giphy, TGIF and Discord GIFs, for which no licence was found; the report recommends withdrawing
them. No takedown of a GIF pack was found (shallow search). GitHub can disable a whole repository when
a notice covers all of it, so any pack is safer in a repository of its own.

## Limits

GIPHY's support site, Pixabay and Pexels refused direct requests and were read through a third-party
service; check them in a browser before relying on them. The GIPHY storage ban above was read directly
on its developer site.

## Sources

<https://support.google.com/tenor/answer/10455265> · <https://developers.google.com/terms> ·
<https://huggingface.co/datasets/tiagozip/tenor> · <https://tiago.zip/license/> ·
<https://wiki.archiveteam.org/index.php/Tenor> · <https://developers.giphy.com/docs/api/> ·
<https://klipy.com/support/api-terms> · <https://github.com/raingo/TGIF-Release> ·
<https://googlefonts.github.io/noto-emoji-animation/data/api.json> ·
<https://developers.googleblog.com/en/updates-to-emoji-new-characters-new-animation-new-color-customization-and-more/> ·
<https://github.com/microsoft/fluentui-emoji-animated> · <https://archive.org/details/prelinger> ·
<https://docs.github.com/en/site-policy/content-removal-policies/dmca-takedown-policy>
