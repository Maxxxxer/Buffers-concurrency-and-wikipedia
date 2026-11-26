# Buffers, Concurrency, and Wikipedia

A Java project combining a finite-space, finite-time buffer with a Wikipedia mediator and a concurrent socket server. The mediator searches Wikipedia, retrieves and caches page text, collects request statistics, and evaluates structured queries. The server exposes these operations through an encrypted, line-oriented JSON protocol.

## Project components

- **FSFT buffer:** Stores `Bufferable` objects by ID, expires stale entries, and evicts the least recently used entry when full. Public operations are synchronized.
- **Wikipedia mediator:** Uses JWiki through the `WikiClient` interface for search, page retrieval, categories, and editor information. Tracks popular terms and request load.
- **Socket server:** Handles clients using a fixed thread pool, access tokens, sessions, and optional per-request timeouts.
- **Structured queries:** Supports queries over pages, categories, and authors with conditions and optional ordering.

## Requirements and build

- JDK 17 or newer. The Gradle build targets Java 17.
- A compatible Gradle installation. This repository does not include a Gradle wrapper.
- Network access to Maven Central to download dependencies and to Wikipedia for live queries.

From the project root:

```sh
gradle build
```

Run the JUnit tests separately with:

```sh
gradle test
```

The test report is generated at `build/reports/tests/test/index.html`. Tests use JUnit 5 and Mockito; some tests may depend on timing or network behavior.

**Server entry point:** `build.gradle` configures `fsft.wikipedia.WikiMediatorServer` as the application main class, but that class currently has no `main` method. Consequently, `gradle run` does not start the server as supplied. To run it, add a launcher or create a server from your own Java code and keep that process alive. No standalone command-line client is included.

## Buffer usage

Implement `Bufferable` to supply a unique string ID, then create a buffer:

```java
import fsft.fsftbuffer.Bufferable;
import fsft.fsftbuffer.FSFTBuffer;
import java.time.Duration;

record Item(String id, String value) implements Bufferable {}

FSFTBuffer<Item> buffer = new FSFTBuffer<>(100, Duration.ofMinutes(5));
buffer.put(new Item("example", "cached value"));
Item item = buffer.get("example");  // null if absent or stale
boolean refreshed = buffer.touch("example");
```

The default capacity is 32 entries with a 180-second timeout. `get` updates recency but does not extend expiry; `touch` refreshes expiry. Expired entries are removed during access or insertion rather than by a background cleanup task.

## Wikipedia mediator

```java
import fsft.wikipedia.WikiMediator;
import java.time.Duration;

WikiMediator mediator = new WikiMediator();
var matches = mediator.search("computer science", 5);
String page = mediator.getPage("Computer science");
var popular = mediator.zeitgeist(Duration.ofMinutes(10), 5);
int peak = mediator.peakLoad(Duration.ofMinutes(1));
var results = mediator.executeQuery("get page where title is 'Computer science' asc");
```

`executeQuery` throws `InvalidQueryException` for invalid syntax. Conditions can use `title`, `category`, or `author`, and parenthesized conditions can be combined with `and` or `or`; sorting can be `asc` or `desc`. The implementation supports only certain combinations, so inspect `WikiMediator` for evaluation details.

The default mediator has a 256-entry, 300-second page cache. Failed page fetches can return and cache an empty string; search failures can return an empty list. Empty results therefore do not necessarily mean that a page or search result does not exist.

## Socket protocol

`WikiMediatorServer` starts listening when constructed. Its constructor accepts a port and concurrency level, with an overload for a data directory and mediator. A caller can create a user through `addUser(username)`, retain the returned access token, and eventually call `shutdown()`. The default data directory is `wiki-data/`; user token hashes are stored in `users.json`. Sessions exist in memory and are cleared on shutdown. The default mediator does not persist request statistics.

Each socket message is one line: JSON encrypted using `cryptography.AESCipher`; responses are encrypted in the same way. The server uses a fixed key defined in its source. A client must use the same cipher and key, and the wire format is **not plain JSON or HTTP**. The following show the JSON **before encryption**, not data to send directly with curl or netcat:

```json
{"id":"1","type":"initiate_session","access_token":"YOUR_TOKEN"}
```

A successful session response contains `status`, `id`, and `session_key`. Include that session key in later requests. Supported requests are:

| Type | Additional fields | Result |
| --- | --- | --- |
| `search` | `searchTerm`, `limit` | Matching page titles |
| `getPage` | `pageTitle` | Page text |
| `zeitgeist` | `duration`, `limit` | Most requested terms |
| `peakLoad` | `duration` | Maximum request count in a window |
| `query` | `query` | Structured-query results |

Durations and optional `timeout` values are in seconds. For example, the JSON before encryption for a search is:

```json
{"id":"2","type":"search","session_key":"YOUR_SESSION_KEY","searchTerm":"computer science","limit":5,"timeout":10}
```

Responses use `status` (`success` or `failed`), an optional `id`, and either `response` or `error`. Successful operation responses also include `session_key`.

This is a coursework implementation: its hard-coded shared encryption key and custom protocol are not suitable for protecting a production service. Use a trusted environment for experiments.

## Repository layout

```text
src/main/java/fsft/fsftbuffer/   Buffer and Bufferable interface
src/main/java/fsft/wikipedia/    Mediator, server, Wikipedia client and query errors
src/main/java/cryptography/      Token, encryption and password-hashing utilities
src/test/java/fsft/              Buffer, mediator and server tests
build.gradle                     Java, application and test configuration
ai_use_disclosure/                AI use disclosure and reflection
```

The original project description is available through the [assignment link](https://ubc-ece.craft.me/U4Jv5yd9dLJfhc). See the [AI use disclosure](ai_use_disclosure/README.md) for the accompanying documents.
