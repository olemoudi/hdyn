# How HDYN works

## Tracking: cheap at rest, precise only while travelling
Lessons taken from rwilco (battery) and znhr (reliability).

| State | What runs | Cost |
|---|---|---|
| At a stay | Geofence EXIT r=150 m around the stay (Play Services), activity transitions (WALKING/RUNNING/ON_BICYCLE/IN_VEHICLE/STILL enter), watchdog every 30 min (cached position, else one Wi-Fi/cell fix) | ~0: no GPS, no polling |
| Something said "moving" | `TrackingService` PROBE: Wi-Fi/cell every 15 s, max 5 min | small; after 2 empty probes in an hour, walking events are ignored for that hour (the geofence still works) |
| Departure confirmed | TRACK: GPS every 10 s until arrival; no fix for 3 min (metro) → Wi-Fi/cell every 30 s; below 20 % battery or past the daily GPS budget → Wi-Fi/cell only | the only real cost, bounded by `gpsBudgetMin` and logged per day in `BatteryLedger` |

Starting the foreground service from the background is allowed by Android for geofence and activity
transition events and for apps exempt from battery optimisation (the setup asks for it). The service,
the geofence and the activity registration are re-armed at boot, after an app update and by the watchdog
(Play Services drops them on its own updates). Pausing tracking removes all of them.

## Detection (`core/detect/TripDetector`)
A pure state machine over fixes (accuracy ≤ 150 m): UNKNOWN → STAYING → MOVING → STAYING.
- Departure: a fix farther than 150 m + its accuracy from the stay. **Dated backwards** to the activity
  that said "moving" (± 1 min) or to the last time the phone was seen at the stay; the doubt is kept
  (`startUncertaintyS`) and trips whose start is unsure by > 4 min are not timed in comparisons.
- Arrival: the trailing run of fixes within 100 m of their centre that also barely moves (mean speed net of
  accuracy < 0.35 m/s, so a slow walk that turns round is not a stay), lasting 3 min at a known place /
  5 min elsewhere. **Dated** to the first fix of that run near its centre. Waiting longer to be sure never
  changes a measured duration.
- Coming back where it left (< 250 m): a loop, kept if the path was ≥ 500 m (walks, runs, errands).
- No fix for 30 min while moving ends the trip at the last fix, excluded from statistics by default.
- A stop shorter than 12 min at an unknown spot followed by more travel is merged into one trip
  (`KnowledgeOps.merge`): a bus stop, a platform, a quick errand.

### Late departures: timed anyway
A departure noticed late (a skipped probe, a slow geofence) leaves a gap between "last seen there" and the
first fix. What a trip needs is its *duration*, and only the first stretch is unseen: its length is known
(place → first fix) and so is the pace of the next minutes. `TripBuilder.refineStart` times it from that
(doubt ≈ 35 % of the stretch + 1 min), so a walk counts again; not for a vehicle first seen within 500 m (a
wait at a stop could hide there). `Trip.startEstimated` marks it; trips stored before 0.1.7 are re-timed once
from their track (`KnowledgeOps.refineStoredStarts`). The user can also set the departure
(`KnowledgeOps.setStart`, `Trip.startByUser`). The gap itself shrinks: the first motion since standing still
dates a departure for up to 60 min (a STILL clears it), and at rest **passive positions** (`PassiveWatch`:
other apps' fixes, PRIORITY_PASSIVE, batched ≤ 10 min, no radio of HDYN's) keep "last seen" fresh — they only
confirm the stay; departures are still noticed by the geofence and activity transitions (a location broadcast
may not start the service in the background).

## Legs and modes (`TripBuilder`)
Intervals between fixes → still / walk / bike / vehicle by speed (net of accuracy) and the activity
reported at that moment; gaps > 90 s at > 4 m/s are a vehicle underground. Blips < 1 min are absorbed; still
next to a vehicle ≥ 1 min is a WAIT leg. Car vs public transport, by evidence a person would use (each one a
`Reason` shown to the user): waited before boarding (+2), underground gaps (+3), transfer (+2), long walk to the
vehicle (+1), vehicle from the door (−2), vehicle stops at OSM stops (+2) / not at stops (−1). ≥ 2 → transit.
A user correction teaches the same-way trips (`KnowledgeOps.setUserMode`, `learnMode`).

## Places
Anchors (user) and learnt places (every trip end creates or joins one; centre drifts towards stays). A
learnt place is "known" from 2 visits. Stays fill a 168-bucket hour-of-week histogram; from it HDYN guesses
home (nights) and work (weekday hours) and asks once.

Adding an anchor: where the phone is (one fix), on the map, or from text. **Text** — "Share → HDYN" from any
map app (`ACTION_SEND`), a `geo:` link (`ACTION_VIEW`), or pasted — goes through `core/geo/GeoLinks`
(geo URIs, Google/OSM/Apple URLs, bare decimals; Google's `!3d!4d` place beats its `@` camera). A short
link (`maps.app.goo.gl`) is resolved by `net/ShortLinks`, reading `Location` headers hop by hop, never a
page. **The map** (`ui/places/OsmMap` + `PlacePicker`, after rwilco's) is osmdroid with OSM tiles,
opt-in (`Settings.mapTiles`, asked on first open; turning it off deletes the tile cache in `cacheDir`),
inverted on the dark scheme; tap to pin, radius circle, other places faint, blue dot, address search via
the platform `Geocoder`.
The same opt-in shows a **trip on the map** (`ui/trip/TrackMap`, shared setup in `ui/map/OsmSetup`):
the track coloured by leg, start hollow, end filled, merged stops as dots; pan and pinch inside the list
(`TouchOwningFrame`), recentre, full screen. Without the opt-in, the map-less drawing and an offer to turn
it on (OSM then sees the areas of the trips you open). Logs say which path was used, never the point or the text.

**Time per place** (`analysis/PlaceTime`): stays are rebuilt from trips (arrive at A, the next trip leaves A;
the stay going on now counts up to now; gaps > 14 days are not trusted) — nothing extra stored. Per place:
9 weeks of hours, the average of complete weeks, last-4-weeks time and visits, usual arrival and leaving
(medians). Shown on the place screen and as "this week, by place" on Places.
**Suggested anchors**: a learnt place with ≥ 4 h over ≥ 3 visits in 4 weeks, or ≥ 6 visits however short
(`Insight.SuggestPlace`); and **spots** (`analysis/Spots`): short stops merged into trips are kept as
`Trip.stops` (position, duration, `visit` = walked or cycled next to it; vehicle on both sides = jam, light or
platform, never counted); stops on foot within 100 m on ≥ 4 different days of 6 weeks, away from any place
(also "not a place" ones), are suggested (`Insight.SuggestSpot`). "Save" opens the place dialog; "Not a
place" ignores the place or stores an ignored place at the spot. Saved as an anchor, later visits stop being
merged into trips and become stays.

## Analysis
- Routes = trips between two known places; variants = mode family + path (Jaccard of ~250 m cells ≥ 0.45).
- Head-to-head between variants on **trips that left within ±15 min on the same kind of day** (otherwise all
  pairs): P(faster) and the median difference. "Consistent" = P ≥ 0.75 and ≥ 1 min. Matching matters: a
  route used mostly at rush hour looks slower than it is.
- Routes look at the last 2 years (`Routes.HORIZON_DAYS`) and only at trips that still have a track.
- Insights: faster variant, best departure time split, slow weekday, trend (last 28 days vs the 84 before),
  place guesses. Weekly summary: time moving by mode vs the 8-week average.
- **Well done** (`Insight.positive`): when the advice is already followed it turns into congratulations —
  `AlreadyBest` (≥ 70 % of the route's last 8 timed trips go by its consistently fastest way, replacing the
  `FasterVariant` advice), `GoodTiming` (the same for the better departure time), and a trend that got faster.
- "Did you notice?" notification: analysis is recomputed when the knowledge changes (a trip ended); the most
  important insight not told yet goes out as one silent notification, at most one a day, never while the app
  is open (`AppContainer.tellNewInsight`, `Settings.notifiedInsights`).

## Battery
The user picks Low / Medium / High (`PowerLevel`: 20 / 45 / 90 min of GPS a day off the charger); each shows
the most a day can cost. Android gives no per-app drain, so HDYN's share is an **estimate**
(`core/battery/BatteryCost`: GPS 60 mA, Wi-Fi/cell 8 mA, 0.15 mAh a probe, 1 mAh/day at rest, over the
capacity read from the charge counter) — deliberately on the high side. Next to it, the **measured** whole-
phone drain from level samples taken when HDYN is awake anyway (watchdog, service, app shown); a drop counts
only between two unplugged samples < 3 h apart with the level not rising (`DrainSampler`). Time on the
charger counts for nothing (GPS minutes there do not touch the budget). Settings and diagnostics show the
average %/day, the maximum and its day, today, and the phone's drain.

## Steps
The phone's hardware step counter (`TYPE_STEP_COUNTER`, counted by a low-power chip whatever HDYN does) is
read where HDYN is awake anyway (watchdog, service changes, app shown): no wake-up, no battery cost
(`tracking/StepCounter`, `data/StepsStore`). The increase between two readings is spread over that time by
local day (`core/steps/Steps`; matters only across midnight); a reboot (boot count) restarts the counter;
the first reading is a baseline. Steps per day are kept 10 years (a few bytes a day), travel in the backup
(`BackupPayload.steps`) and feed `StepStats`: today, last 30 days, totals per week/month/year/all, averages
(7/30/365/all), by weekday, weekdays vs weekends, 12 months, best day/week/month. Only steps taken with the
phone on you count.

## Long-term: bounded for years
- **Tracks thin with age** (`store/Retention`, daily from the watchdog at rest): ~12 m for 60 days, 40 m
  this year and last, 100 m from 2 calendar years back, no track from 4 back (the trip, its times, places,
  mode, legs and distance stay). Route analysis compares 250 m cells, so thinning changes no variant
  (`RetentionTest`). Learnt places seen once and not for 180 days are forgotten; at most 400 learnt places.
  Anchors and "not a place" are never touched. Measured: ~145 B per simulated trip gzipped; real tracks
  ~3× that while fine, a fraction once thinned.
- **Backups never grow the repository** (`store/BackupRotation`, `backup/GitHubReleases`): every version of
  a *file* stays in git history for good (and ciphertext does not delta-compress), so backups are **assets of
  the `hdyn-backup` release** instead, which leave nothing behind when deleted. Kept: today's, one 1–8 days
  old and one ~1–5 weeks old (`hdyn-<slot>-<date>.hdyn`; the previous daily is promoted to weekly when the
  weekly is 7 days old, the weekly to monthly when the monthly is 30). Upload under a temporary name first,
  then rename/delete, so a failure never leaves no backup. An empty repository gets a README (a release needs
  a commit to tag). Restore lets the user pick one. The old format (0.1.0–0.1.2: a file in the repo, plus
  `BackupSplit` yearly archives) is still restorable and is deleted after the first release-asset backup.
- Caches: transit stops ≤ 120 tiles (refetched after a year), map tiles ≤ 40 MB, diagnostic log 2×256 KB,
  battery ledger 14 days, notified insight ids ≤ 300.

## Data
`knowledge.hdyn` (gzipped JSON, defaults omitted) is everything learnt and the backup.
`detector.json` (small, rewritten each step), `journal.jsonl` (the trip in progress, append-only, deleted at
the end). Backup: `HDYN|v1|salt|iv|AES-256-GCM(gzip(BackupPayload))`, key PBKDF2-SHA256 600k from the user's
passphrase; uploaded with the GitHub contents API to the user's private repo (public repos are refused).
