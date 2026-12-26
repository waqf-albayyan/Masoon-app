import Foundation

/// The wrist's durable outbox: append-only, FIFO, survives termination.
///
/// An `actor` deliberately. The project builds with
/// `SWIFT_STRICT_CONCURRENCY: minimal`, so Sendable violations in
/// `WCSessionDelegate` are **not** caught at compile time — and those callbacks
/// arrive off the main queue. Actor isolation is the only thing actually
/// serialising reads and writes here, so it has to be real rather than a
/// convention.
///
/// Records leave the queue on exactly one signal: the phone echoing their
/// `event_id` in a snapshot's `ackedEventIds`. `didFinish userInfoTransfer`
/// proves the payload reached the phone's WatchConnectivity daemon, which is not
/// the same as it reaching `plan_event` — the app may have been killed in
/// between. Trusting the transfer callback would lose completions.
public actor WatchQueueStore {

    /// A full queue rejects the next action explicitly; only acknowledgement
    /// or an authorized account wipe removes unacknowledged records.
    public static let defaultCapacity = 500

    public static let shared = WatchQueueStore(fileURL: defaultFileURL())

    public enum QueueIssue: String, Error, Sendable, Equatable {
        case capacityReached
        case unreadableQueue
        case writeFailed
    }

    private var lastIssue: QueueIssue?
    private let fileURL: URL
    private let capacity: Int
    private var cache: [WatchPendingEvent]?
    /// Monotonic per-wrist ordinal for `payload.watch_seq`. Audit only.
    private var nextSeq: Int64 = 0

    public init(fileURL: URL, capacity: Int = WatchQueueStore.defaultCapacity) {
        self.fileURL = fileURL
        self.capacity = max(1, capacity)
    }

    /// The queue file in the supplied container or application support directory.
    public static func defaultFileURL(
        containerURL: URL? = nil,
        fileManager: FileManager = .default
    ) -> URL {
        let base = containerURL
            ?? fileManager.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fileManager.temporaryDirectory
        try? fileManager.createDirectory(at: base, withIntermediateDirectories: true)
        return base.appendingPathComponent("masoon-watch-queue.json")
    }

    // MARK: - Reads

    public func pending() -> [WatchPendingEvent] { load() }

    public func count() -> Int { load().count }

    /// Nonthrowing reads retain API compatibility, but their empty result must
    /// always be paired with this recoverable storage status in the UI.
    public func issue() -> QueueIssue? {
        let records = load()
        if let lastIssue { return lastIssue }
        return records.count >= capacity ? .capacityReached : nil
    }

    /// Drives the pending overlay: a row the learner has completed on the wrist
    /// reads as `.completed` immediately, before the phone has seen anything.
    public func hasPendingCompletion(taskUid: String, dateISO: String) -> Bool {
        load().contains { $0.taskUid == taskUid && $0.dateISO == dateISO }
    }

    // MARK: - Writes

    /// Appends unless an identical `(accountScope, planId, taskUid, dateISO)` is already queued —
    /// double-taps on a small screen are common, and two completions for one
    /// task instance are noise the phone would have to reconcile.
    /// Returns the stored record, or nil when it was a duplicate.
    @discardableResult
    public func append(_ makeRecord: (Int64) -> WatchPendingEvent) throws -> WatchPendingEvent? {
        var records = try writableRecords()
        let seq = nextSeq
        let record = makeRecord(seq)
        guard !records.contains(where: {
            $0.planId == record.planId && $0.accountScope == record.accountScope &&
            $0.taskUid == record.taskUid && $0.dateISO == record.dateISO
        }) else { return nil }

        guard records.count < capacity else {
            lastIssue = .capacityReached
            throw QueueIssue.capacityReached
        }
        records.append(record)
        try persist(records)
        nextSeq = seq + 1
        return record
    }

    /// Removes exactly the acknowledged ids. Anything not named stays queued.
    public func acknowledge(eventIds: Set<String>) throws {
        guard !eventIds.isEmpty else { return }
        let records = try writableRecords()
        let remaining = records.filter { !eventIds.contains($0.eventId) }
        guard remaining.count != records.count else { return }
        try persist(remaining)
    }

    /// Sign-out / account switch / erase-my-data. The queue is dropped whole:
    /// its records belong to an account that is no longer signed in, and the
    /// ingestor would refuse them anyway on `account_scope`.
    public func wipe() throws {
        try persist([])
        nextSeq = 0
    }

    // MARK: - Storage

    private func load() -> [WatchPendingEvent] {
        if let cache { return cache }
        let data: Data
        do {
            data = try Data(contentsOf: fileURL)
        } catch {
            // A missing first-run file is empty. Other I/O failures must not
            // authorize overwriting possibly unreadable pending history.
            let failure = error as NSError
            if failure.domain == NSCocoaErrorDomain && failure.code == NSFileReadNoSuchFileError {
                cache = []
                return []
            }
            lastIssue = .unreadableQueue
            return []
        }
        do {
            let records = try JSONDecoder().decode([WatchPendingEvent].self, from: data)
            cache = records
            nextSeq = (records.map(\.watchSeq).max() ?? -1) + 1
            return records
        } catch {
            // Retain the exact bytes in place. Every mutating entry point
            // refuses to overwrite them until an explicit account wipe.
            lastIssue = .unreadableQueue
            return []
        }
    }

    private func writableRecords() throws -> [WatchPendingEvent] {
        let records = load()
        if lastIssue == .unreadableQueue { throw QueueIssue.unreadableQueue }
        return records
    }

    private func persist(_ records: [WatchPendingEvent]) throws {
        let data = try JSONEncoder().encode(records)
        // `.atomic` writes to a temporary file and renames: a crash or a
        // watchdog kill mid-write leaves the previous queue intact rather than a
        // truncated file. The cache is updated only after the write succeeds.
        do {
            try data.write(to: fileURL, options: .atomic)
            cache = records
            lastIssue = nil
        } catch {
            lastIssue = .writeFailed
            throw error
        }
    }
}
