<p align="center">
  <img alt="quickshop plugin banner" src="img/banner.png">
</p>

<h1 align="center">minecraft-plugin</h1>

<p align="center">
  <strong>The Minecraft half of <a href="https://github.com/quick-systems/quickshop">quickshop</a>.</strong>
</p>

<p align="center">
  Polls quickshop for paid but undelivered orders, runs each product's commands
  on the server and announces the sale.
</p>

<p align="center">
  <img alt="Spigot / Paper" src="https://img.shields.io/badge/Spigot%20%2F%20Paper-1.8.8%20to%20latest-ed8106?logo=minecraft&logoColor=white">
  <img alt="Folia" src="https://img.shields.io/badge/Folia-supported-ed8106">
  <img alt="Velocity" src="https://img.shields.io/badge/Velocity-3.3%2B%2C%204.x%20tested-1197d1">
  <img alt="Java 8 target" src="https://img.shields.io/badge/Java-8%20bytecode%2C%2017%20on%20Velocity-007396?logo=openjdk&logoColor=white">
  <img alt="Maven" src="https://img.shields.io/badge/build-Maven-c71a36?logo=apachemaven&logoColor=white">
</p>

<p align="center">
  <a href="https://quickshop.kotelek.dev">Live site</a> &nbsp;&bull;&nbsp;
  <a href="https://discord.gg/HJJtYx3jJT">Discord</a>
</p>

---

## What it is

A single jar that delivers quickshop orders on a Minecraft server or a
Velocity proxy. A player buys a rank in the web store, and a few seconds later
the commands of that product run on the server.

The plugin holds **no payment credentials**. It authenticates to the quickshop
API with a shop id and an API key, claims orders that are already paid for, and
never sees a card or a Stripe key.

One jar covers **Spigot and Paper from 1.8.8 through the latest release**,
**Folia 1.20.1 or newer**, and **Velocity 3.3 or newer** (tested on Velocity
4.x). The plugin is tested on every Minecraft version from 1.8.8 through 26.4:

- Spigot, Paper and their forks read `plugin.yml`. Everything they load is Java
  8 bytecode with `api-version: 1.13`, which older servers ignore.
- Folia reads the same `plugin.yml`, which declares `folia-supported: true`.
  See [Folia](#folia).
- Velocity reads `velocity-plugin.json` from the same jar and loads only the
  `dev.xkotelek.quickshop.velocity` classes, which are built for Java 17, the
  minimum Velocity 3.3 runs on. See [Velocity](#velocity).

## Build

Needs Maven and JDK 17 or newer. The proxy classes target Java 17, everything
else still targets Java 8.

```bash
mvn clean package
```

The build has five modules:

| Module | What | Built for |
|---|---|---|
| `core` | Delivery, the quickshop API client and the update check. No server API. | Java 8 |
| `bukkit` | The Spigot and Paper entry point, `plugin.yml` and `config.yml` | Java 8, against spigot-api 1.16.5 |
| `folia` | The Folia scheduler, loaded only on Folia | Java 8, against folia-api 1.20.1 |
| `velocity` | The Velocity entry point and `velocity-plugin.json` | Java 17, against velocity-api 3.4.0 |
| `dist` | Shades the four into the released jar | |

The build runs the unit tests of every module and the jar lands in
`dist/target/quickshop-<version>.jar`. The version is the `revision` property
in the root `pom.xml`, and every module and both plugin descriptors take it
from there. The GitHub Actions workflow in
[`.github/workflows/maven.yml`](.github/workflows/maven.yml) builds and tests
every push to `main` and every pull request into it with a read-only token.
Only pushes to `main` reach the separate release job, which publishes the jar
built for that push when no release exists yet for the version in `pom.xml`. The
job after it sends the same jar to
[Modrinth](https://modrinth.com/plugin/quickshop-webstore) when that version is
not there yet. It needs a `MODRINTH_TOKEN` repository secret, and copies the
supported Minecraft versions from the newest version on Modrinth.

## Install

1. Drop the jar into your server's `plugins/` folder, or the proxy's
   `plugins/` folder on Velocity.
2. Start the server once so it writes `plugins/quickshop/config.yml`.
3. Fill in the config below, then run `/quickshop reload`
   (`/quickshopv reload` on Velocity) or restart.

## Configuration

`plugins/quickshop/config.yml`:

| Key | What | Where to find it |
|---|---|---|
| `shopId` | The shop this server delivers for | quickshop dashboard, your shop, **Settings** |
| `apiKey` | A shop key or an account key | see [API keys](#api-keys) below |
| `serverInternalIp` | This server's internal address, exactly as set on its server mode | Proxy networks only. Leave blank on a single server. |
| `checkIntervalSeconds` | Poll interval, minimum 3 | default `5` |
| `deliverToOfflinePlayers` | Deliver even when the buyer is offline | default `true` |
| `broadcastBoughtMessage` | Announce the sale to everyone, or only to the buyer | default `true` |
| `boughtMessage` | The lines sent on a sale | supports `%player%` and `%item%`, colour codes come from the template only |
| `debug` | Verbose logging | `false` |
| `update-check.enabled` | Check GitHub for a newer release | default `true` |
| `update-check.interval-hours` | Hours between checks, `0` checks only at startup | default `24`, kept between 1 and 720 |
| `update-check.download` | Download and verify a newer jar to `plugins/quickshop/updates/` | default `false` |

### API keys

quickshop has two kinds of key. Either one goes into `apiKey`, with the shop's
ID in `shopId`:

| Key | Where to create it | Works for |
|---|---|---|
| Shop key | your shop's **Settings**, Connecting your server, **Create a key for this shop** | Only that shop |
| Account key | **Account**, Credentials, **New credential** | Every shop you own or help run, including shops added later |

A key is shown in full only once, when it is created, so copy it right away.
It can only list a shop's undelivered orders, claim them, report a failed
command and test the connection. It cannot change products, refund or see
payouts. A shop key used with another shop's `shopId`, or an account key for a
shop you no longer own or help run, is refused with
`No shop with that id for this key`. A team member's key works only while their
role in the shop is Manager or Support, since the other roles may not deliver
orders. In both cases `/quickshop test` reports a failed connection. An account
holds at most 10 keys. Delete one on the **Account** page and it stops working
at once.

### Product commands and variables

A product in the quickshop dashboard holds up to 20 console commands, one per
line, run top to bottom. Write them without the leading `/`; quickshop drops
it if you type one. For example:

```text
lp user {player} parent add vip
broadcast &a{player} &7just bought &a{product}&7. Thank you!
```

Commands can use these variables:

| Variable | Becomes | Filled in by |
|---|---|---|
| `{player}` | The buyer's nickname. `{{player}}` and `%player%` work too. | this plugin, when the command runs |
| `{product}` | The product's name, with the chosen option if it has options | quickshop, when the order is placed |
| `{price}` | The price of one unit in the store, before sales and promo codes, e.g. `9.99` | quickshop, when the order is placed |
| `{currency}` | The shop's currency code, e.g. `USD` | quickshop, when the order is placed |
| `{shop}` | The shop's name | quickshop, when the order is placed |
| `{order_id}` | The order's ID, e.g. `order_3f9c2a1b7d4e6f80` | quickshop, when the order is placed |

quickshop splits the lines and fills in its variables before the order reaches
the plugin, so each order arrives as a plain list of commands with only
`{player}` left in them. Multi-command products and every variable therefore
work with every plugin version, with no update needed. Anything else in braces
is sent to the console exactly as written.

`/quickshop reload` reads the config again, repairs missing or mistyped keys the
same way a restart does, and applies a new `checkIntervalSeconds` straight away.

### Who sees the sale

`broadcastBoughtMessage: true` announces every sale server-wide. Set it to
`false` and only the buyer gets the message. Nothing is sent if they are
offline. An order with a failed command sends no message either way, and an
empty `boughtMessage` list sends nothing at all. Colour codes inside a product
name or a nickname have no effect in the message. The setting applies to every
order this server delivers.

### Proxy networks

For several backend servers behind BungeeCord, Waterfall or Velocity, open
**Server modes** in the quickshop dashboard and add one mode per server, each
with that server's internal address such as `10.0.0.5:25565`. Set
`serverInternalIp` on each server to exactly the same text, port included, and
give every product a server mode. Each backend then runs only the orders routed
to it and orders without a server mode. A backend that leaves
`serverInternalIp` blank runs every order of the shop, also those meant for
other servers.

The shop owner's plan limits how many different internal addresses the modes of
one shop can have: 1 on Free and 5 on Pro. Network has no plan limit. A shop
holds at most 30 modes on any plan.

One cart can hold products of several server modes. quickshop then splits the
order into one part per server and lists each part to the plugin like an order
of its own, with the ID `<order id>~<part>`. Each backend claims and runs only
its own part, and the order is delivered once every part is. Orders and parts
without a server mode are offered to every backend, and only the one that
claims them runs them.

A single server needs none of this. On Velocity the plugin can also run on the
proxy itself, see [Velocity](#velocity). BungeeCord and Waterfall have no
build of their own: there the jar goes on each backend server only.

### Velocity

Put the same jar into the proxy's `plugins/` folder. Velocity 3.3 or newer
loads it from `velocity-plugin.json`. The plugin itself needs Java 17, but
Velocity sets its own minimum: Velocity 4.4.0 is built for Java 25 and does not
start on Java 21 (`UnsupportedClassVersionError`, class file version 69), so
run the proxy on the Java its release asks for. Tested on Velocity 3.5.1 and
4.4.0. The proxy polls, claims and journals orders exactly like a server, with
the same `config.yml` keys in `plugins/quickshop/` on the proxy, and runs each
command on the proxy console. Use it for products whose commands are proxy
commands, such as `lpv user {player} parent add vip` for LuckPerms on Velocity.

What differs from a server:

- The command is `/quickshopv` with the alias `/qsv`, so it never hides
  `/quickshop` of the backends. It takes `help`, `test` and `reload` with the
  same permissions, `quickshop.test`, `quickshop.reload` and `quickshop.admin`
  for both. Velocity has no operators, so grant them with a permissions plugin.
  The console may always run them.
- A buyer counts as online while connected to any server of the network, both
  for `deliverToOfflinePlayers: false` and for the bought message.
- `broadcastBoughtMessage: true` sends the message to every player on the
  network and to the proxy console.
- Velocity has no main thread. Orders run one after another on a
  `quickshop-delivery` thread, each command waits for the one before it, and a
  command still running after 30 seconds is logged, does not count as failed,
  and the next one starts.
- The proxy never rewrites `config.yml`, so its comments stay. A missing or
  mistyped key is logged at start and on `/quickshopv reload`, and its default
  is used.

On a network that delivers on the proxy and on backends, add a mode for the
proxy too, for example with the internal address `proxy` (it counts towards the
plan's limit), set `serverInternalIp: 'proxy'` in the proxy's config and give
every product a mode. Otherwise the proxy can claim an order meant for a
backend, and a command such as `give` does not exist on the proxy console.

### Folia

On Folia every task goes through the region schedulers instead of the Bukkit
scheduler, which Folia does not allow:

| Task | Spigot and Paper | Folia |
|---|---|---|
| Polling and claims | Bukkit async scheduler | async scheduler |
| Product commands, journal replay | main thread | global region, where Folia runs console commands |
| Bought message to the buyer, `/quickshop test` answer | main thread | the player's own region, or the global region for the console |
| Bought message to everyone | `broadcastMessage` on the main thread | each player's own region, for every player with `bukkit.broadcast.user`, and the console |

Folia's own `broadcastMessage` reaches only operators, so the plugin sends the
announcement to each player itself.

The plugin detects Folia at runtime and loads its Folia classes only there, so
nothing changes on other servers. Product commands still run with the console's
permissions. Folia runs them on the global region, so a command that changes a
player in another region must support Folia itself.

## How delivery works

Every few seconds the plugin asks quickshop for undelivered orders, up to 10
pages of 50 per poll. The next poll carries on where the last one stopped and
starts over from the oldest order once it reaches the end of the queue, so any
number of orders held for offline buyers never hide newer orders. A poll that is
still running when the next one is due is skipped.

quickshop keeps every page under 512 KiB. If a page still cannot be read, the
plugin asks for the same page with 10 orders, then with 1, and logs a warning
once for that page. An order too large to send through the API is listed
without its commands. The plugin logs it once and leaves it for the shop owner
to deliver by hand, and the orders behind it are delivered as usual.

**Claiming.** Before it runs anything the plugin claims the order. Only the
server whose claim quickshop confirms runs the commands. Any other server, or a
second poll on the same server, is told the order is already delivered and
skips it, so a paid order runs once. Only the seller can have it run again,
after a [failed command](#server-stats-and-failure-reports).

**Claim token.** Each claim carries a random `claim_token` that the plugin
writes to the delivery journal before it sends the claim. quickshop stores the
token when it marks the order delivered. A repeated claim with the same token
is answered `claimed: true` again, and a different token or no token gets
`409 already_delivered`.

When the answer to a claim is lost (a timeout, a reset or a gateway error
page), the order stays in the journal as pending and the plugin retries it
with the same token on every poll and on the next start, so it runs once even
when quickshop had already marked it delivered. Only an answer about the order
itself settles a pending claim: a confirmed claim, `409` (already delivered,
refunded, disputed, too large, or failed and waiting for the seller) or
`404 Order not found`. An authentication or configuration error, such as a wrong
`apiKey` or `shopId` after a reload, keeps the claim pending, and it is retried
with the same token once the config is fixed. Each pending claim remembers the
shop it was sent for and is always retried for that shop, so changing `shopId`
never drops a claim that quickshop had already recorded.

When a claim is answered `409 disputed`, quickshop hands the order back as
undelivered and lists it again once the dispute is closed in the seller's
favour, and the plugin claims and runs it then.

Older plugin builds send no token and keep the earlier behaviour. A quickshop
server that predates claim tokens answers a claim with `error: false` and no
`claimed` field. This build counts that answer as a claim, so orders keep being
delivered, and logs a warning once that two servers polling the same shop may
both run an order until quickshop is updated.

**All commands run.** An order holds every command of a product once per unit
bought, for every product in the cart. The plugin runs all of them in order, at
most 50 per server tick, so a large order is spread over several ticks. An order
without commands still uses one of those 50, and the orders finished in one
tick leave the journal in one write. A command that fails is logged with its
position in the order, and the remaining commands and orders still run. The
order then shows as failed in quickshop, see
[Server stats and failure reports](#server-stats-and-failure-reports).

**Nicknames.** A nickname must be 3 to 16 letters, digits or underscores, the
same rule quickshop applies at checkout. An order with a missing or invalid
nickname is never claimed or run. It stays undelivered and is logged once.

**Delivery journal.** Each claimed order is kept in
`plugins/quickshop/delivery-journal.json` with its buyer, its commands and how
many of them have run, and is removed once all of them have run. The progress
of each command goes to `delivery-journal.json.progress` next to it, and
`delivery-journal.json.lock` keeps two plugin instances from writing at once.
Before each command runs, the plugin also writes that it started it. If the
server stops or crashes in between, the plugin carries on with the leftover
entries on the next start from the first command that has not run yet, and logs
each one. A command that was running when the server stopped may or may not
have taken effect, so it is never run again: the plugin logs a warning with the
exact command so you can check it and run it by hand if needed. Such an order
is not claimed again either, so a payment dispute opened while the server was
down cannot list it for delivery a second time. Every command therefore runs at
most once when the server process crashes or is killed. The journal is written
with each command without waiting for the disk, so after a power cut or an
operating system crash the last lines can be lost and the last command may run
again. With `deliverToOfflinePlayers: false` a leftover entry, or an order
whose buyer left between the claim and the delivery, waits until its buyer is
online, unless one of its commands has already started.

The journal holds at most 256 orders and 4 MiB. Waiting orders never block
other buyers: when the journal holds nothing but waiting orders and a new order
does not fit, the oldest waiting ones are delivered right away with a warning,
only as many as the new order needs, and the new order is claimed on the next
poll. While any order in the journal is still being claimed or delivered, no
waiting order is released and new orders wait on quickshop until the journal
drains. An order that is larger than the whole journal on its own is never
claimed and never releases a waiting order. It is logged once and stays
undelivered, so deliver it by hand.

Before the first command of an order that waited in the journal (for its buyer,
for room, or across a restart) runs, the plugin sends the claim again with the
same claim token. Only when quickshop still confirms it do the commands run. A
refunded or disputed order is dropped from the journal with a warning instead,
and an order quickshop cannot be reached for keeps waiting until it can.

On a stop or a server reload the plugin waits up to 21 seconds for claims that
are still running, and an instance that has been stopped never writes the
journal again. Do not edit the file while the server is running. If it cannot
be read or holds more than it allows, the plugin logs an error, leaves the file
as it is and delivers nothing until the file is fixed or moved away and the
server is restarted.

### Server stats and failure reports

Every poll that starts at the beginning of the queue
(`GET /api/plugin/orders/undelivered` without a cursor) also sends `players`,
`max_players`, `platform` (such as `Paper 1.21.4`, `Folia 1.21` or
`Velocity 3.4.0`) and `version` (the plugin version), which the shop's
**Servers** page shows. On Spigot, Paper and Folia the player counts are
read on the main thread, or Folia's global region, and cached for the async
poll; on Velocity the proxy's player count and its configured `show-max-players`
are read directly. A value that cannot be read is left out, and a quickshop
that does not know these parameters ignores them.

A product command counts as failed when the server does not know it, it returns
false or it throws. From Minecraft 1.13 a vanilla command that reports an error
counts too, such as `give` for a buyer who is offline: Paper and Folia hand its
feedback to the plugin, and on Spigot and older Paper the plugin reads the
console lines. A plugin command that only prints its own error message counts as
successful. From 1.13 the plugin also turns the `sendCommandFeedback` game rule
off while the console runs a command and then back on, except on Folia, so
operators do not see delivery commands in chat.

After the first failed command of an order the plugin sends one
`POST /api/plugin/orders/fail` with the shop, the order ID, the claim token and
a short error of at most 300 characters. quickshop puts the order back to not
delivered, shows it as **Failed** with the error and does not hand it out again
on its own, so the commands that did work are not repeated by accident. The
order waits until someone uses one of these on its page:

- **Retry delivery**, for the owner and team members with the Manager or
  Support role. The plugin picks the order up on its next poll, without a
  restart, and runs all of its commands again, also those that worked, as the
  products have them now. If a product or option of the order is gone, the
  original commands run. In an order split over several servers, parts that
  were delivered do not run again.
- **Mark as delivered**, for the owner only. The plugin never runs the order
  again.

The report runs on the async thread, at most once per delivery of an order, and
is never retried. If it does not reach quickshop or is refused with a 429, the
order stays delivered there and only the server log shows the failure. Its
answer never changes the delivery: the other commands of the order run as usual.
A 404, as from an older quickshop, is logged once and only with `debug: true`.

### Rate limits

quickshop limits how often the servers of one shop may call it: **180
order-list requests a minute**, 300 claims, 120 failure reports and 20
connection tests a minute per shop. Every server that delivers for the shop
shares these limits, whichever key it uses. Each page of a poll is one
order-list request, so a server polling every 5 seconds makes 12 a minute while
the queue fits on one page and up to 120 a minute while it works through a long
queue. Several servers of one shop with long queues, or a very short
`checkIntervalSeconds`, can reach the limit.

When quickshop answers a poll or a claim with `429 Too Many Requests`, the
plugin pauses its polls and claims:

- for as long as the `Retry-After` header asks, in seconds or as an HTTP date,
  plus a little jitter so the servers of one shop do not all come back at the
  same moment;
- without a usable header, for an exponential backoff with jitter that starts
  at 2.5 to 5 seconds and doubles on every further 429;
- never longer than 10 minutes at a time.

A 429 never drops or reruns an order. A claim that is refused with 429 stays
in the delivery journal and is sent again with the same claim token after the
pause, an order that was not claimed yet stays undelivered in quickshop and is
listed again, and the next poll carries on from the page that was refused.
The plugin logs one warning when quickshop starts answering 429, at most once
an hour. Further 429s are logged only with `debug: true`. `/quickshop test`
says when the shop is rate limited and how long to wait.

## Update check

Shortly after the server or proxy starts, and then every `interval-hours`, the plugin
asks the official GitHub releases of
[quick-systems/minecraft-plugin](https://github.com/quick-systems/minecraft-plugin/releases)
for the latest release (`releases/latest`, so drafts and pre-releases never
count). The request runs on its own background thread with short timeouts, so
a slow or unreachable GitHub never holds up the server. A failed check logs one
short warning and is tried again at the next interval.

The result only goes to the server or proxy console. Players never get a message.

- Up to date: one line such as `quickshop is up to date (installed 1.9.0, latest release 1.9.0).`
- Update available: the installed version, the latest version and the release
  link. This is logged once per new version for as long as the server runs, so
  later checks stay quiet until an even newer release appears.

Versions compare part by part, so `1.10` is newer than `1.9`, `v1.6` equals
`1.6` and `1.6` equals `1.6.0`. A suffix marks a pre-release that sorts below its
release: `1.7.0-beta` is newer than `1.6` but older than `1.7.0`.

```yaml
update-check:
  enabled: true
  interval-hours: 24
  download: false
```

`enabled: false` turns the check off and no request is made to GitHub at all.
`interval-hours: 0` checks only at startup. Missing keys are added with these
defaults on the next start or `/quickshop reload`. On Velocity the defaults
apply and the file stays as it is.

### Optional download

With `download: true` the plugin also downloads `quickshop-<version>.jar` from
that same official release. Downloads only follow `https` links on
`github.com`, `api.github.com`, `objects.githubusercontent.com` and
`release-assets.githubusercontent.com`, and are capped at 10 MiB. Before the file
is kept, the plugin checks that its size and SHA-256 digest match the release
(a release without a digest is refused), that it is a readable jar and that the descriptor
the running platform loads, `plugin.yml` on a server and `velocity-plugin.json`
on Velocity, names `quickshop` with the release version and a main class that
is in the jar. Servers and proxies download the same jar. It is written to a
`.part` file first and then moved to
`plugins/quickshop/updates/quickshop-<version>.jar`. A file that is already
there and verifies is not downloaded again.

The running jar is never touched and the Bukkit `update` folder is not used. To
activate the update, stop the server, replace the quickshop jar in `plugins/`
with the downloaded file and start the server again.

## Deploying an update

Deploy quickshop first and release the plugin jar after it. A push to `main`
with a new `revision` in the root `pom.xml` publishes the jar, and the update check then
offers it to every server, so hold the push until the new quickshop is live. Against an
older quickshop this build keeps delivering with known limits, and logs a
warning once when it detects one (an order list without `next_cursor`):

- The older order list holds only the oldest 50 undelivered orders. Orders the
  plugin will not run (an invalid nickname such as a Bedrock `.Name`, another
  server, or a buyer who is offline with `deliverToOfflinePlayers: false`) stay
  in that list, and once all 50 are such orders no newer order is seen. The
  plugin logs this as a warning. Deliver those orders by hand or update
  quickshop.
- The older list has no size limit. A list larger than 1 MiB is read up to
  1 MiB and the complete orders in it are delivered, the rest on later polls.
  An order larger than 1 MiB on its own cannot be read and blocks the orders
  behind it until it is delivered by hand.
- Exclusive claims across several servers, refund and dispute holds at claim
  time, failed orders with **Retry delivery** and the page size limits only work
  once quickshop has been updated.

## Commands and permissions

`/qs` is an alias of `/quickshop`.

| Command | What | Permission |
|---|---|---|
| `/quickshop help`, or `/quickshop` alone | Shows the version and the commands | none, anyone can run it |
| `/quickshop test` | Tests the API connection | `quickshop.test`, default op |
| `/quickshop reload` | Reloads the config | `quickshop.reload`, default op |

`quickshop.admin` (default op) grants both `quickshop.test` and
`quickshop.reload`.

On Velocity the same subcommands are `/quickshopv` and `/qsv`, see
[Velocity](#velocity).

## Verify

- `/quickshop test`, or `/quickshopv test` on Velocity, should answer
  *"Connected to the API successfully."* If not, re-check `shopId` and `apiKey`.
- Make a test purchase in your shop. The plugin claims the order within a few
  seconds, runs every command of the product and sends the message.

## Related repositories

| Repo | What |
|---|---|
| [**quickshop**](https://github.com/quick-systems/quickshop) | The storefront this plugin delivers for. |
| [**minecraft-plugin**](https://github.com/quick-systems/minecraft-plugin) | This repo. |
| [**quickshop-themes**](https://github.com/quick-systems/quickshop-themes) | Community CSS themes for quickshop storefronts. |
| [**quickpay**](https://github.com/quick-systems/quickpay) | Payments for Discord servers and websites, on the same Stripe Connect plumbing. |
| [**quickpay-bot**](https://github.com/quick-systems/quickpay-bot) | The Discord bot half of quickpay. |

## License

[PolyForm Noncommercial 1.0.0](LICENSE), with one addition: any Minecraft server
may run the plugin to deliver quickshop orders, also when the server earns money.
You may read, change and share the code for any noncommercial purpose. Selling the
plugin or building a paid product on it needs written permission. Copyright 2025 to
2026 [xKotelek](https://kotelek.dev).

Not an official Minecraft product. Not approved by or associated with Mojang or
Microsoft.
