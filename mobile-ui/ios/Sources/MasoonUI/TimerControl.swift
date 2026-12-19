// Monotonic study timer. Redraws never determine earned time.
import Foundation
import SwiftUI

/// Only the accumulated duration travels between presentations. An uptime
/// anchor is valid for one uninterrupted, explicitly started interval.
public struct StudyTimer {
    public private(set) var elapsed: TimeInterval
    private var anchor: SuspendingClock.Instant?
    private var banked: TimeInterval
    public var isRunning: Bool { anchor != nil }

    public init(elapsed: TimeInterval = 0) {
        self.elapsed = elapsed
        self.banked = elapsed
    }

    public mutating func start(at now: SuspendingClock.Instant = SuspendingClock.now) {
        guard !isRunning else { return }
        anchor = now
    }

    public mutating func refresh(at now: SuspendingClock.Instant = SuspendingClock.now) {
        guard let anchor else { return }
        let delta = anchor.duration(to: now).components
        let seconds = Double(delta.seconds) + Double(delta.attoseconds) / 1e18
        elapsed = max(elapsed, banked + seconds)
    }

    public mutating func pause(at now: SuspendingClock.Instant = SuspendingClock.now) {
        guard isRunning else { return }
        refresh(at: now)
        banked = elapsed
        anchor = nil
    }
}

public struct TimerControl: View {
    @Environment(\.locale) private var locale
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.isEnabled) private var isEnabled
    @State private var localTimer = StudyTimer()
    private let suppliedTimer: Binding<StudyTimer>?
    private let externalElapsed: Binding<TimeInterval>?
    private let externalRunning: Binding<Bool>?

    public init(timer: Binding<StudyTimer>) {
        suppliedTimer = timer
        externalElapsed = nil
        externalRunning = nil
    }

    /// Keep the original two-binding API for standalone controls.
    public init(elapsed: Binding<TimeInterval>, isRunning: Binding<Bool>) {
        suppliedTimer = nil
        externalElapsed = elapsed
        externalRunning = isRunning
        _localTimer = State(initialValue: StudyTimer(elapsed: elapsed.wrappedValue))
    }

    private var timer: StudyTimer {
        get { suppliedTimer?.wrappedValue ?? localTimer }
        nonmutating set {
            if let suppliedTimer {
                suppliedTimer.wrappedValue = newValue
            } else {
                localTimer = newValue
                externalElapsed?.wrappedValue = newValue.elapsed
                externalRunning?.wrappedValue = newValue.isRunning
            }
        }
    }

    private var elapsed: TimeInterval { timer.elapsed }
    private var isRunning: Bool { timer.isRunning }

    public var body: some View {
        VStack(spacing: MasoonSpacing.lg) {
            Text(MasoonNumerals.elapsedString(elapsed, locale: locale))
                .font(.system(.largeTitle, design: .default, weight: .bold))
                .monospacedDigit()
                .foregroundStyle(MasoonColors.textPrimary)
                .accessibilityLabel(Text(locale.studyText("الوقت المنقضي", "Elapsed time")))
                .accessibilityValue(Text(accessibleElapsed))

            Button(action: toggle) {
                HStack(spacing: MasoonSpacing.sm) {
                    Image(systemName: isRunning ? "pause.fill" : "play.fill")
                        .accessibilityHidden(true)
                    Text(isRunning ? locale.studyText("إيقاف مؤقت", "Pause") : (elapsed > 0 ? locale.studyText("متابعة", "Resume") : locale.studyText("ابدأ", "Start")))
                }
                .font(.masoon(.headline))
                .foregroundStyle(MasoonColors.onPrimary)
                .frame(minWidth: 160, minHeight: MasoonMetrics.minTarget)
                .background(isRunning ? MasoonColors.primaryEmphasis : MasoonColors.primary)
                .clipShape(Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(isRunning ? locale.studyText("إيقاف المؤقت مؤقتاً", "Pause timer") : locale.studyText("تشغيل المؤقت", "Start timer")))
        }
        .task(id: isRunning) {
            while isRunning && !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(1)) } catch { return }
                guard !Task.isCancelled, isRunning else { return }
                timer.refresh()
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { timer.pause() }
        }
        .onChange(of: isEnabled) { _, enabled in
            if !enabled { timer.pause() }
        }
        .onDisappear { timer.pause() }
        .onChange(of: externalRunning?.wrappedValue, initial: true) { _, running in
            guard let running, running != isRunning else { return }
            if running && scenePhase == .active && isEnabled {
                timer.start()
            } else {
                timer.pause()
            }
        }
        .onChange(of: externalElapsed?.wrappedValue) { _, value in
            if let value, value != elapsed, !isRunning {
                localTimer = StudyTimer(elapsed: value)
            }
        }
    }

    private func toggle() {
        guard scenePhase == .active, isEnabled else { return }
        if isRunning { timer.pause() } else { timer.start() }
        MasoonHaptics.lightImpact()
    }

    private var accessibleElapsed: String {
        let total = Int(elapsed)
        let m = MasoonNumerals.format(total / 60, locale: locale)
        let s = MasoonNumerals.format(total % 60, locale: locale)
        return locale.studyText("\(m) دقيقة و\(s) ثانية", "\(m) minutes \(s) seconds")
    }
}
