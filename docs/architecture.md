# How HDYN works

## Tracking: cheap at rest, precise only while travelling
Lessons taken from rwilco (battery) and znhr (reliability).

| State | What runs | Cost |
|---|---|---|
| At a stay | Geofence EXIT r=150 m around the stay (Play Services), activity transitions (WALKING/RUNNING/ON_BICYCLE/IN_VEHICLE/STILL enter), watchdog every 30 min (cached position, else one Wi-Fi/cell fix) | ~0: no GPS, no polling |
| Something said "moving" | `QuietCheckWorker`: up to 3 single Wi-Fi/cell positions (30 s, 2 min, 5 min), **no service, so no notification** | tiny; after 2 empty rounds in an hour, a walking event gets one position 3 min later instead, and only if the walking has not stopped by then (ignoring it missed 5 real departures in 2 days, 0.1.8). RUNNING never backs off: one position after 30 s and then every 2 min while the phone says running (≤ 2 h) |
| Departure confirmed | `TrackingService`: GPS every 10 s until arrival; no fix for 3 min (metro) → Wi-Fi/cell every 30 s; off the charger, below 20 % battery or past the daily GPS budget → Wi-Fi/cell only (looked at every minute: plugging in brings GPS back) | the only real cost, bounded by `gpsBudgetMin` and logged per day in `BatteryLedger` |

**Quiet by default** (the owner, 2026-12-23): HDYN notifies to suggest something relevant, nothing else. The one
exception is Android's: a service reading positions must show a notification, so it runs only during a confirmed
trip. The end-of-trip note is off unless turned on (`Settings.tripEndNote`). A departure confirmed by a quiet
check starts the service from the background, which needs the battery-optimisation exemption; a geofence exit does not.

Starting the foreground service from the background is allowed by Android for geofence and activity
transition events and for apps exempt from battery optimisation (the setup asks for it). The service,
the geofence and the activity registration are re-armed at boot, after an app update and by the watchdog
(Play Services drops them on its own updates **and on ours**: after boot or an app update everything is
registered again whatever our own record says — `armTracking(force = true)`). Pausing tracking removes all of them.

## Detection (`core/detect/TripDetector`)
A pure state machine over fixes (accuracy ≤ 150 m): UNKNOWN → STAYING → MOVING → STAYING.
- Departure: a fix farther than 150 m + its accuracy from the stay. **Dated backwards** to the activity
  that said "moving" (± 1 min) or to the last time the phone was seen at the stay; the doubt is kept
  (`startUncertaintyS`) and trips whose start is unsure by > 4 min are not timed in comparisons.
- Arrival: the trailing run of fixes within 100 m of their centre that also barely moves (mean speed net of
  accuracy < 0.35 m/s, so a slow walk that turns round is not a stay), lasting 3 min at a known place /
  5 min elsewhere. **Dated** to the first fix of that run near its centre. Waiting longer to be sure never
  changes a measured duration.
- Coming back where it left (< 250 m): a loop, kept if the path was ≥ 500 m (walks, runs, errands). The path is measured in
  **hops** (`pathLengthM`): to the next fix farther than 1.5 × both fixes' doubt (25 m at least). Until 0.1.17 each step lost
  the doubt, so with positions every 5 s and ±18 m a whole run measured 0 m and was thrown away as a wander (`RunDetectionTest`).
- **A run** (the phone says RUNNING): laps of a track fit in the stay radius, so a stay also needs no hops; a STILL of < 1 min
  between two RUNNING (kerbs) is the same run; the departure is dated from its first stride even if a fix up to 10 min
  later was still near the stay (`DetectorState.runSince`). Indoors on a treadmill nothing departs: steps only.
- A trip thrown away logs what was measured: `path= far= fixes= acc=median/p90 ran=`.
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

### No trip lost, none doubled, never blind (0.1.15 review)
- **A trip leaves the journal only once it is on disk**: knowledge, then detector state, then `journal.clear()`. A process killed or a
  full disk in between repeats the arrival at the next fix; `KnowledgeOps.addTrip` ignores a trip it already has. (Before, the
  journal went first: dying there lost the trip.) `Tracker` logs a failure and goes on; it never throws into the service.
- **A clock that ran ahead and was put right** (`TripDetector.clockPutBack`): everything dated in that future is brought back, or
  each later fix would look stale until the hour came round. Same for the re-registration ages (`in 0 until …`).
- **No fix at all since the trip began** counts as dark too (a trip that starts in the metro searched by GPS to the end).
- **An update never installs during a trip** (`Updates.busy`): it waits for the watchdog at rest or the next check.
- The zone is read at each trip, not once per process (a flight).
- **`diag/Issue`**: one card on Home for what only the user can fix, the worst first: damaged file, full phone, "Restricted"
  battery, backup failing > 3 days, Android's unused-app restrictions (they take the permissions of an app nobody opens, and
  HDYN is one not to open), and > 24 h without a position. Never notified (quiet).

## Legs and modes (`TripBuilder`)
Intervals between fixes → still / walk / bike / vehicle by speed (net of accuracy) and the activity
reported at that moment; gaps > 90 s at > 4 m/s are a vehicle underground. Blips < 1 min are absorbed; still
next to a vehicle ≥ 1 min is a WAIT leg. Car vs public transport, by evidence a person would use (each one a
`Reason` shown to the user): waited before boarding (+2), underground gaps (+3), transfer (+2), long walk to the
vehicle (+1), vehicle from the door (−2), vehicle stops at OSM stops (+2) / not at stops (−1). ≥ 2 → transit.
Halting between two rides without walking is no evidence. Over 60 km by vehicle, neither are lost positions, waits
on the way or changes with < 300 m on foot, and the other signs count 1 with 3 needed: a drive has jams and breaks.
Sitting in the car before leaving is no wait for a bus (nobody walked to it), and walking pace next to a ride is the
ride unless the phone said "walking" (`CarTripTest`, from a real log). The user's corrections are logged with the legs. Gaps must be ≥ 10 % of the ride.
OSM stop tiles are asked for only where the phone halts, not all along a motorway.
**Runs**: what the phone called running, or a pace ≥ 2.3 m/s held on foot, for ≥ 5 min; not next to a ride (it may be the
ride, crawling). Up to 3 min of walking between two runs is part of the run. Stretches with ≤ 5 min of walking between them add up
to those 5 min (run, walk, run). After a halt the phone says "still" for a while longer: a running pace within 3 min of it is running.
**Halts in a run** (lights, a drink; `RunPausesTest`): found on the raw fixes (within 15 m, or their doubt, at < 0.75 m/s), gathered into one
spot so trembling adds no metres, and timed from the fixes around them at the runner's speed. `RunInfo.pausedS` is out of the pace, the
splits and the active time; **fastest times keep it**: a record is by the clock on the wall. Walking is not a halt. With Wi-Fi/cell only
(GPS budget spent) halts under ~1 min are not seen. A runner's stop ends the trip after 5 min, also by a known place, and two
runs < 12 min apart at the same spot are joined wherever it is, the rest counting as a halt. A run's numbers (`Trip.run`: length, time,
kilometre splits, fastest 1/5/10 km, half, marathon) are measured on the raw fixes when the trip ends (`activity/Runs`),
because the kept track is simplified by shape and no longer knows the pace. The departure is dated by a guess, so the way
to the first fix is timed at the pace of the first minutes; blind for > 5 min, or named a run by the user, it has only
length and time and enters no fastest-time record (`ActiveTest`).
A user correction teaches the same-way trips (`KnowledgeOps.setUserMode`, `learnMode`).

## Places
Anchors (user) and learnt places (every trip end creates or joins one; centre drifts towards stays). A
learnt place is "known" from 2 visits. Stays fill a 168-bucket hour-of-week histogram; from it HDYN guesses
home (nights) and work (weekday hours) and asks once.

**One place, one record** (`PlaceMerge`, the owner's rule, 2026-12-27): centres closer than 80 m, the smallest circle there is, are the
same place; when HDYN learnt one of the two by itself, closer than the smaller of their circles. Joined when a place is saved (the
dialog says so first when the other is also the user's; what was just saved wins) and in the regular maintenance, for learnt centres
that drift and older data. Visits, hours, trips and trials add up; route keys and views in the settings follow the id that stays.
Home and work are never joined, nor "not a place" ones.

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
(medians). Shown on the place screen.
**"Name this place?"** (`analysis/Naming`): first on Places, and a line on Home. Every learnt place without a name gone
to on ≥ 2 days of the last 90, plus the frequent spots, by time spent + half an hour a visit. It asks for less than
the suggestions below because it is only a list the user looks at; "do not ask" keeps the place among the others.
Naming a place is what makes it an anchor: the UI no longer has a word for "anchor".
**Suggested anchors**: a learnt place with ≥ 4 h over ≥ 3 visits in 4 weeks, or ≥ 6 visits however short
(`Insight.SuggestPlace`); and **spots** (`analysis/Spots`): short stops merged into trips are kept as
`Trip.stops` (position, duration, `visit` = walked or cycled next to it; vehicle on both sides = jam, light or
platform, never counted); stops on foot within 100 m on ≥ 4 different days of 6 weeks, away from any place
(also "not a place" ones), are suggested (`Insight.SuggestSpot`). Places shows them through `Naming`. Saved as an anchor, later visits stop being
merged into trips and become stays.

## Explore (`analysis/Explore`, `ui/explore`, `ui/map/TripsMap`)
One engine and one panel for the Explore tab, each place and each route. A `TripView` says which trips (place, other end,
direction, modes, days, seasons, departure window, dates), how they are grouped and what is measured; `Explore.run`
answers it from the trips kept, off the main thread, storing nothing.
- A time stands on **timed** trips only; counts and totals on all but the excluded. Under 3 trips a bar is faint and says so.
- Times per trip over several routes mix long and short ones, so the panel says it instead of letting a weekday look slow.
  These are descriptions, not findings: nothing here says "faster" (that needs the evidence below).
- Tapping a bar narrows the view (back undoes it) or opens its route. `narrow` keeps exactly the bar's trips (`ExploreTest`).
- Seasons are whole months (December–February is winter), turned round south of the equator.
- Views saved with a name live in `Settings.views` (≤ 30) and so in the backup: `TripView` serial names are frozen.
- **Map**: one line per way (its latest track, wider with more trips) or every trip, ≤ 150 lines, framed on the lines that
  hold 9 of 10 trips. In a page the map is half the screen high: one finger scrolls the page, two move the map
  (`TwoFingerFrame`) and a tap opens it full screen, where one finger moves it and a tap on a place or line says what it is
  and offers its screen (tapping again takes the next line underneath). Same opt-in as the other maps; without it, the same shapes drawn plain.
- Mode colours are told apart with colour-blind vision too (checked in pairs, light and dark): on a map colour is all a line has.

## Analysis
- Routes = trips between two known places; variants = mode family + path (Jaccard of ~250 m cells ≥ 0.45).
- Head-to-head between variants on **trips that left within ±15 min on the same kind of day** (otherwise all
  pairs): P(faster) and the median difference. Matching matters: a route used mostly at rush hour looks slower
  than it is.
- **Evidence** (`Stats.evidence`): Mann-Whitney in standard errors, within half-hour groups. "Consistent" = P ≥ 0.75,
  ≥ 1 min and evidence ≥ 3.0 (`Routes.SURE_Z`). What is *searched for* (the best departure split, a slow weekday)
  needs 3.7, a trend 3.4: it is looked at again after every trip, so chance gets hundreds of goes. Until 0.1.11
  there was no such test and pure noise "found" something in about 9 of 10 simulated years. `FalseFindingsTest` keeps it
  honest: a year with no real difference yields advice in under 5 % of simulations (measured: under 2 %). **Touch a
  threshold only with that test, which also checks that real differences are still found.**
- Routes look at the last 2 years (`Routes.HORIZON_DAYS`) and only at trips that still have a track.
- **Insights** (`Insight.where` says on which screen): Home has only what can be acted on: *advice* (faster variant,
  better departure time, map, timetable), a trial's answer, and the home/work question. Trends and slow weekdays are
  on their route; places to save, in Places. Advice carries what it is worth **a year** at the pace of the last three
  months (`Yearly`), is sorted by it, and is dropped under 2 h a year, when already followed (≥ 70 % of the last 8
  trips) or while something is being tried on that route.
- **When to leave** (`Departures`): latest departure that arrives by the target on 9 trips out of 10. The target is the
  usual arrival or the user's (`Settings.arriveBy`). The allowance is the ⌈0.9 (n+1)⌉-th of the usual way's durations,
  of trips leaving within ±30 min when there are 9, so the promise holds for a *new* trip (`DeparturesTest`: 91 %);
  with 5–8 trips it is the slowest so far, and says so. Home shows the next trip expected: one made on half of the same
  weekdays lately, from where the phone is; from noon, tomorrow's first. Not trips home, unless a time was set. It
  knows nothing of the day's traffic and says so. Computed only while Home is shown: no battery.
- **Trials** (`Trials`, `Knowledge.trials`): "try it 5 times", from a map or timetable proposal or a way with few trips.
  Tries are recognised by themselves (the line followed, or the variant), compared with the usual way after 5 (evidence
  ≥ 2.3: one question, asked once) and closed; 90 days at most. A faster one then adds up what it saved. ≤ 50 kept.
- **Cost of a route** (`Yearly.cost`): hours a year and hours waiting; Routes are listed by it.
- Weekly summary: time moving by mode vs the 8-week average.
- "Did you notice?" notification: the advice worth most not told yet, or a trial's answer, as one silent notification,
  at most one a day, between 19 and 22 h (time to read it, and tomorrow to try it), never while the app is open; a tap
  opens the route (`AppContainer.tellNewInsight`, called when the analysis changes and by the watchdog, awake anyway).

## Compared with the map (`core/roads`, `roads/RoadsRepo`)
Opt-in (`Settings.compareWithMap`). Is there a better way the user has never tried?
- **Privacy**: streets come from OpenStreetMap (Overpass) by fixed grid tiles (`RoadTile`: 0.05°; main roads by
  0.25° for the middle of drives > 12 km), in random order. The set of tiles does show the general area
  travelled; never places, tracks or endpoints. Routing is done on the phone (`RoadGraph`, Dijkstra over
  directed street pieces: one-ways, access, forbidden turns, lights and turns cost time).
- **Battery**: `RoadsWorker`, daily at most, only charging and on unmetered Wi-Fi, ≤ 7 min and ≤ 40 tiles a run;
  a busy server is retried 10, 20, 40… min later (5 times), keeping the tiles already downloaded.
  A route is looked up once and again after 180 days (30 if the usual way changed, or if a place moved).
- **Storage**: tiles are gzipped in `cacheDir/roads` (≤ 40 MB) only while work is pending, then deleted. Kept:
  `mapchecks.json`, ≤ 40 routes at 1–3 KB each; not in the backup (derived).
- **Honest times**: the user's track is laid on the same streets (`follow`; no fit → no verdict), and the ratio
  between its real time and its empty-road time scales the saving. A drive counts parking to parking. Suggested
  (`MapAdvice`, `Insight.MapRoute`) from 2 min (1 on foot) and 8 %, or 500 m (150) and 12 % shorter in about the
  same time — and only if no trip went that way: once tried, real times decide. Not known: traffic, roadworks,
  restricted zones (the card says so).

## Compared with public transport (`core/transit`, `transit/TimetablesRepo`)
Opt-in (`Settings.compareTransit`). Metro, Metro Ligero, Cercanías and EMT in Madrid (the owner's choice, 2026-12-24;
interurban buses left out: 74 MB).
- **Privacy**: the published GTFS files of whole networks, the same for everybody (`MadridTransit.FEEDS`; each has
  the public Mobility Database archive as second source). Not even an area is revealed. No real-time queries: those
  would tell which stops.
- **Battery and storage**: `TimetablesWorker`, only charging and on unmetered Wi-Fi. ~23 MB in `cacheDir/timetables`,
  read without unpacking and deleted when done; only when a route is due (new, 30 days old, place or hour moved) and
  at most weekly. Kept: `transitchecks.json`, ≤ 40 routes at ~1 KB; not in the backup.
- **The day**: `TimetableBuilder` keeps one kind of day (workday, Saturday, Sunday) and the hours needed, taking the
  date with most trips so a holiday is not taken for normal. An expired timetable is still used and the card says so:
  **Metro's official file was withdrawn; the archived one is from May 2025**. `frequencies.txt` counts for Metro only —
  EMT's repeats trips already listed one by one.
- **The journey**: `JourneyPlanner` (connection scan, ≤ 4 rides; a change must save 3 min): walk at the user's own
  pace, street to platform, wait, rides, changes. The figure is the median of leaving at each minute ±15 around the
  usual one, so a lucky connection does not count.
- **Suggested** (`TransitAdvice`, `Insight.TransitRoute`) from 4 min and 15 % less than the user's real median, never
  when already travelled that way (real times decide) nor with a network missing.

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

## Activity (`core/activity`, `ui/activity`)
What the body did, from what is already kept (no new sensing, no battery cost): today against the step goal, a week, month
or year by steps, metres on foot, running, cycling or active time, the runs, a map and the records (`Active`).
- Metres on foot = the runs as measured + the larger of (other steps × stride, from the height in Settings) and the walking
  legs of trips: neither sees everything, and adding them would count twice.
- A period under way is compared with the same days of the one before, and only if there is data for all of that one.
- No calories, heart rate or floors: the phone cannot measure them, and an invented number is worse than none.

## Screens and "back" (`ui/HdynRoot`, `ui/Kept`)
`Nav` is a stack of details over a history of tabs, saved across process death. Each entry has its own saved state (scroll,
filters, choices) and its own `KeptScreens` map in memory: the last answer of each slow calculation (`loaded`; without it a
list would come back empty and lose its scroll) and each map's camera (`MapState`). Both are dropped when it is closed.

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
  a commit to tag). "Check access" makes the release: GitHub's `permissions.push` is the user's right, not the token's, so a
  read-only token looked fine and then failed with 403 every night. Restore lets the user pick one. The old format (0.1.0–0.1.2: a file in the repo, plus
  `BackupSplit` yearly archives) is still restorable and is deleted after the first release-asset backup.
- Map and timetable answers ≤ 40 routes each; streets and timetables deleted after each comparison.
- **Leftovers** (`data/Leftovers`, daily): half-written `.part` files > 1 h old, all but the newest `knowledge.bad-*`,
  `knowledge.before-restore` after 30 days. An unreadable steps or settings file is set aside as `.unreadable`, one of each.
  Only bytes that do not decode are "unreadable": a read that fails is retried, then thrown with nothing touched.
- **Seen by the user** (Settings → Storage, `data/StorageUse`): Android's own total for the app, its parts, the yearly pace, the
  last backup and all those on GitHub; map images and copies set aside can be deleted there.
- Map images: osmdroid trims rows but never shrinks its file, so above 40 MB the cache is deleted when the process starts, and
  its database is closed before deleting (`OsmSetup.clearCache`).
- Caches: transit stops ≤ 120 tiles (gzipped, refetched after a year), map tiles ≤ 40 MB, diagnostic log 2×256 KB,
  battery ledger 14 days, notified insight ids ≤ 300.

## Backup: size and what comes back
- **Only what is needed** (0.1.15): positions written with 5 decimals (`DegreesSerializer`, ~1 m; the 15 of a Double are noise that does not
  compress, ~30 % of the file) and gzip at its best level. Older files shrink at their next write.
- **Never a good backup lost to an empty phone** (`BackupRotation.wouldLose`): an automatic backup under 40 % of the biggest one kept is
  refused (`MUCH_SMALLER`) — a damaged file or a new phone not yet restored would replace all three in five weeks. "Back up now" overrides.
- **Undo** (`KnowledgeRepo.undoRestore`): trips and places as before the last restore, for 30 days, and undoable itself.
- **Phone to phone** (`data_extraction_rules.xml`, Android 12+): the system's own transfer carries `knowledge.hdyn` and `steps.json`; no cloud.
- **Size**: `BackupGrowthTest` makes 8 trips a day of ~7 km for years with daily steps and 300 places: ~0.8 MB the first
  year, ~0.3–0.6 MB each one after (tracks thin with age). GitHub holds three copies at most. The owner's real file was
  10 KB after its first five days.
- **Carried**: places, trips, names, trials, steps, settings (arrival times, dismissed and told findings). Not carried,
  on purpose: token and passphrase, the trip in progress, and what is worked out again (map and timetable answers, stops).
- **Uploaded** when any of that changed (until 0.1.11 only a change in trips or places counted, so settings and steps could be missed).
- **Restore** (`KnowledgeOps.restore`): the backup, plus the trips and anchors this phone made after it, joined to the
  backup's places. It is not cut short by leaving the screen, and one-time corrections run again for an old backup.

## Data
`knowledge.hdyn` (gzipped JSON, defaults omitted) is everything learnt and the backup.
`detector.json` (small, rewritten each step), `journal.jsonl` (the trip in progress, append-only, deleted at
the end). Backup: `HDYN|v1|salt|iv|AES-256-GCM(gzip(BackupPayload))`, key PBKDF2-SHA256 600k from the user's
passphrase; uploaded with the GitHub contents API to the user's private repo (public repos are refused).
