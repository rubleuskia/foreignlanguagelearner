import Charts
import SwiftData
import SwiftUI

struct ActivityDashboardView: View {
    @Environment(\.modelContext) private var context
    @Environment(\.dynamicTypeSize) private var typeSize
    @AppStorage(SourceLanguage.activeKey) private var activeLanguage = "pl"
    @State private var period = ActivityPeriod.week
    @State private var anchor = Date.now
    @State private var report = ActivityDashboardReport.empty
    @State private var preparedRequest: ActivityReportRequest?
    @State private var refreshing = false
    @State private var loading = true
    @State private var error: String?
    @State private var selectedDate: Date?
    @State private var account = AccountModel.shared

    private let accent = Theme.accent
    private let surface = Theme.surface
    private var calendar: Calendar {
        var result = Calendar.current
        result.locale = Locale(identifier: AppLanguage.current)
        result.firstWeekday = 2
        result.minimumDaysInFirstWeek = 4
        return result
    }
    private var interval: DateInterval { period.interval(containing: anchor, calendar: calendar) }
    private var request: ActivityReportRequest {
        .init(language: activeLanguage, period: period, anchor: anchor, calendar: calendar)
    }
    private var now: Date { report.updatedAt }

    private var dateLocale: Locale { Locale(identifier: AppLanguage.current) }
    /// Side by side, a title and its count break each other's words at accessibility sizes.
    private var stacks: Bool { typeSize.isAccessibilitySize }
    private var rowLayout: AnyLayout {
        stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout())
    }
    /// The calendar and the chart divide the width into seven; their figures grow no further than the seventh allows.
    private static let largestInGrid = DynamicTypeSize.accessibility2

    /// A `Label`; at accessibility sizes the symbol stands over the words, which need the whole width.
    @ViewBuilder private func label(_ title: String, systemImage: String) -> some View {
        if stacks {
            VStack(alignment: .leading, spacing: 4) {
                Image(systemName: systemImage).accessibilityHidden(true)
                WholeWords(title)
            }
        } else {
            Label(title, systemImage: systemImage)
        }
    }

    var body: some View {
        GeometryReader { geometry in
            let wide = geometry.size.width >= 800 && !typeSize.isAccessibilitySize
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    PlanUsageCard()
                    controls
                    if loading || (preparedRequest != request && error == nil) { ProgressView().frame(maxWidth: .infinity) }
                    if let error {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Activity could not be loaded").font(.headline)
                            Text(error).font(.caption).foregroundStyle(Theme.textSecondary)
                            Button("Try again") { Task { await refresh() } }
                        }.activityCard(surface)
                    }
                    if preparedRequest == request {
                        metrics(wide: wide)
                        if wide {
                            HStack(alignment: .top, spacing: 20) {
                                wordChart.frame(maxWidth: .infinity)
                                phraseProgress.frame(maxWidth: .infinity)
                            }
                            HStack(alignment: .top, spacing: 20) {
                                regularity.frame(maxWidth: .infinity)
                                phraseList.frame(maxWidth: .infinity)
                            }
                        } else {
                            wordChart
                            phraseProgress
                            regularity
                            phraseList
                        }
                    }
                    WholeWords(AppLanguage.text("Reading words and phrase learning are counted separately. Phrase and time history starts with this update. Backups preserve recorded history."))
                        .font(.footnote).foregroundStyle(Theme.textSecondary)
                    WholeWords(AppLanguage.text("Time includes an open reader in the foreground and actual audio playback in the background. Reading and listening together count once."))
                        .font(.footnote).foregroundStyle(Theme.textSecondary)
                }
                .padding(20).frame(maxWidth: 1200).frame(maxWidth: .infinity)
            }
            .background(Theme.background)
            .accessibilityIdentifier("activity.scroll")
            .refreshable {
                async let limits: Void = refreshLimits()
                await refresh()
                await limits
            }
        }
        .tint(accent)
        .interfaceTitle("Activity")
        .task(id: request) { await loadCached(request) }
        .task(id: account.profile.id) { await refreshLimits() }
        .onChange(of: period) { _, _ in selectedDate = nil }
        .onChange(of: anchor) { _, _ in selectedDate = nil }
        .onChange(of: activeLanguage) { _, _ in selectedDate = nil }
    }

    private var controls: some View {
        VStack(spacing: 16) {
            Picker("Period", selection: $period) {
                ForEach(ActivityPeriod.allCases) { Text(AppLanguage.text($0.rawValue)).tag($0) }
            }.pickerStyle(.segmented).accessibilityIdentifier("activity.period")
            if preparedRequest != nil {
                rowLayout {
                    WholeWords(AppLanguage.format("Updated: %@", report.updatedAt.formatted(.dateTime.day().month().hour().minute().locale(dateLocale))))
                    if !stacks { Spacer() }
                    WholeWords(AppLanguage.text("Pull down to refresh"))
                }.font(.caption2).foregroundStyle(Theme.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack {
                Button { move(-1) } label: { Image(systemName: "chevron.left").frame(width: 44, height: 44) }
                    .accessibilityLabel("Previous period").accessibilityIdentifier("activity.previous")
                Spacer(minLength: 4)
                VStack(spacing: 4) {
                    WholeWords(periodTitle).font(.headline).multilineTextAlignment(.center)
                        .accessibilityIdentifier("activity.dates")
                    if interval.contains(.now) {
                        WholeWords(AppLanguage.text("Current period")).font(.caption).foregroundStyle(Theme.textSecondary)
                    } else {
                        Button("Today") { anchor = .now }.font(.caption)
                    }
                }
                Spacer(minLength: 4)
                Button { move(1) } label: { Image(systemName: "chevron.right").frame(width: 44, height: 44) }
                    .disabled(interval.end > .now).accessibilityLabel("Next period")
                    .accessibilityIdentifier("activity.next")
            }
        }
    }

    @ViewBuilder private func metrics(wide: Bool) -> some View {
        if wide {
            HStack(alignment: .top, spacing: 16) {
                wordMetric
                metric("Phrases advanced", value: "\(report.phraseCount)", icon: "bubble.left.and.bubble.right", color: Theme.Answer.positiveText, subtitle: "Different phrases in this period", id: "advanced")
                metric("Phrases learned", value: "\(report.learned)", icon: "graduationcap", color: Theme.textPrimary, subtitle: "Reached level 4", id: "learned")
                timeMetric
            }
        } else {
            wordMetric
            LazyVGrid(columns: [GridItem(.adaptive(minimum: typeSize.isAccessibilitySize ? 260 : 150))], spacing: 12) {
                metric("Phrases advanced", value: "\(report.phraseCount)", icon: "bubble.left.and.bubble.right", color: Theme.Answer.positiveText, subtitle: "Different phrases in this period", id: "advanced", compact: true)
                metric("Phrases learned", value: "\(report.learned)", icon: "graduationcap", color: Theme.textPrimary, subtitle: "Reached level 4", id: "learned", compact: true)
            }
            rowLayout {
                label(AppLanguage.text("Time with books"), systemImage: "clock").font(.subheadline)
                if !stacks { Spacer() }
                WholeWords(duration(report.seconds)).font(.title3.weight(.semibold)).monospacedDigit()
            }.activityCard(surface).accessibilityElement(children: .combine).accessibilityIdentifier("activity.card.time")
        }
    }

    private var wordMetric: some View {
        metric("New reading words", value: "\(report.words)", icon: "book.fill", color: accent,
               subtitle: comparison, id: "words")
    }
    private var timeMetric: some View {
        metric("Time with books", value: duration(report.seconds), icon: "clock", color: Theme.textPrimary,
               subtitle: "Reading and audio", id: "time")
    }
    private func metric(_ title: String, value: String, icon: String, color: Color, subtitle: String, id: String, compact: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 12) {
                Image(systemName: icon).font(.title3).foregroundStyle(color).accessibilityHidden(true)
                Text(value).font(.system(size: compact ? 30 : 36, weight: .semibold, design: .rounded)).foregroundStyle(color)
                    .monospacedDigit().minimumScaleFactor(0.7).lineLimit(1)
                    .accessibilityIdentifier("activity.metric.\(id)")
            }
            WholeWords(AppLanguage.text(title)).font(.subheadline.weight(.medium))
                .frame(minHeight: compact ? 40 : 0, alignment: .topLeading)
            if !compact { WholeWords(AppLanguage.text(subtitle)).font(.caption).foregroundStyle(Theme.textSecondary) }
        }.frame(maxWidth: .infinity, alignment: .topLeading)
            .activityCard(surface).accessibilityElement(children: .combine)
            .accessibilityIdentifier("activity.card.\(id)")
    }

    private var wordChart: some View {
        VStack(alignment: .leading, spacing: 16) {
            WholeWords(AppLanguage.text(period == .day ? "Daily rhythm" : "New words by day")).font(.headline)
            label(AppLanguage.text("Reading words"), systemImage: "circle.fill").font(.caption).foregroundStyle(accent)
            Chart(report.buckets) { bucket in
                BarMark(x: .value(AppLanguage.text("Date"), bucket.start, unit: period == .day ? .hour : .day),
                        y: .value(AppLanguage.text("Words"), bucket.value))
                    .foregroundStyle(accent.gradient).cornerRadius(4)
                    .opacity(bucket.future ? 0.15 : 1)
                    .accessibilityLabel(bucket.start.formatted(.dateTime.locale(dateLocale).day().month().hour()))
                    .accessibilityValue(bucket.future ? AppLanguage.text("Future day") : AppLanguage.format("Words: %d", bucket.value))
                if let selectedDate, selectedDate >= bucket.start, selectedDate < bucket.end, !bucket.future {
                    RuleMark(x: .value(AppLanguage.text("Date"), bucket.start)).foregroundStyle(.gray.opacity(0.5))
                        .annotation(position: .top, alignment: .leading) {
                            Text(AppLanguage.format("Words: %d", bucket.value)).font(.caption.bold())
                                .padding(8).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 8))
                        }
                }
            }
            .chartXScale(domain: interval.start...interval.end)
            .chartYScale(domain: 0...report.chartMaximum)
            .chartXAxis {
                AxisMarks(values: .stride(by: period == .day ? .hour : .day, count: period == .day ? 4 : period == .week ? 1 : 7)) { value in
                    AxisValueLabel {
                        if let date = value.as(Date.self) {
                            Text(date, format: period == .day ? .dateTime.hour(.defaultDigits(amPM: .omitted)).locale(dateLocale)
                                 : period == .week ? .dateTime.weekday(stacks ? .narrow : .abbreviated).locale(dateLocale)
                                 : .dateTime.day().locale(dateLocale))
                        }
                    }
                }
            }
            .chartXSelection(value: $selectedDate)
            // Seven days share the width of the screen, whatever the text size.
            .dynamicTypeSize(...Self.largestInGrid)
            .frame(height: 210).accessibilityIdentifier("activity.chart")
            if report.words == 0 {
                WholeWords(AppLanguage.text("No new reading words in this period. Complete a chapter to add its new words."))
                    .font(.caption).foregroundStyle(Theme.textSecondary)
            }
        }.activityCard(surface)
    }

    private var phraseProgress: some View {
        VStack(alignment: .leading, spacing: 18) {
            WholeWords(AppLanguage.text("Phrase progress")).font(.headline)
            ForEach(2...4, id: \.self) { target in
                let count = report.levelCounts[target, default: 0]
                VStack(alignment: .leading, spacing: 8) {
                    rowLayout {
                        WholeWords(AppLanguage.format("Level %d", target)).font(.subheadline.bold()).foregroundStyle(levelColor(target))
                            .accessibilityIdentifier("activity.level.\(target).title")
                        if !stacks { Spacer() }
                        WholeWords(AppLanguage.format("Phrases: %d", count)).font(.subheadline).monospacedDigit()
                            .accessibilityIdentifier("activity.level.\(target).count")
                    }
                    WholeWords(AppLanguage.text(LearningLevel.title(target))).font(.caption).foregroundStyle(Theme.textSecondary)
                    GeometryReader { proxy in
                        ZStack(alignment: .leading) {
                            Capsule().fill(Theme.divider)
                            Capsule().fill(levelColor(target)).frame(width: proxy.size.width * Double(count) / Double(max(1, report.phraseCount)))
                        }
                    }.frame(height: 6)
                }
            }
            WholeWords(AppLanguage.format("Different phrases: %d · promotions: %d", report.phraseCount, report.promotions))
                .font(.caption).foregroundStyle(Theme.textSecondary)
            WholeWords(AppLanguage.text("Each phrase appears once, at its highest reached level. Manual changes are included."))
                .font(.caption).foregroundStyle(Theme.textSecondary)
        }.activityCard(surface)
    }

    private var regularity: some View {
        let month = calendar.dateInterval(of: .month, for: anchor)!
        let days = calendar.range(of: .day, in: .month, for: anchor)!
        let offset = (calendar.component(.weekday, from: month.start) - calendar.firstWeekday + 7) % 7
        let active = report.activeDays
        return VStack(alignment: .leading, spacing: 16) {
            let heading = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(alignment: .firstTextBaseline))
            heading {
                WholeWords(AppLanguage.text("Consistency")).font(.headline)
                    .accessibilityIdentifier("activity.streak.title")
                if !stacks { Spacer() }
                label(AppLanguage.format("%d day streak", report.streak), systemImage: "flame.fill")
                    .font(.caption).foregroundStyle(Theme.Mark.streak)
                    .accessibilityIdentifier("activity.streak")
            }
            WholeWords(anchor.formatted(.dateTime.month(.wide).year().locale(dateLocale))).font(.subheadline).foregroundStyle(Theme.textSecondary)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 7), spacing: 6) {
                ForEach(0..<7) { index in
                    let weekday = calendar.date(byAdding: .day, value: index, to: calendar.dateInterval(of: .weekOfYear, for: month.start)!.start)!
                    Text(weekday, format: .dateTime.weekday(.narrow).locale(dateLocale))
                        .font(.caption2).foregroundStyle(Theme.textSecondary)
                }
                ForEach(0..<(offset + days.count), id: \.self) { index in
                    if index < offset { Color.clear.frame(height: 32).accessibilityHidden(true) }
                    else {
                        let date = calendar.date(byAdding: .day, value: index - offset, to: month.start)!
                        let hasActivity = active.contains(date)
                        Text("\(index - offset + 1)").font(.caption.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.5)
                            .frame(maxWidth: .infinity).frame(height: 32)
                            .background(hasActivity ? accent.opacity(0.65) : Theme.textPrimary.opacity(date > now ? 0.03 : 0.08), in: RoundedRectangle(cornerRadius: 7))
                            .overlay(RoundedRectangle(cornerRadius: 7).stroke(calendar.isDateInToday(date) ? Theme.textPrimary : .clear, lineWidth: 1))
                            .foregroundStyle(date > now ? .secondary : .primary)
                            .accessibilityLabel(date.formatted(.dateTime.locale(dateLocale).day().month()))
                            .accessibilityValue(AppLanguage.text(date > now ? "Future day" : hasActivity ? "Active day" : "No activity"))
                    }
                }
            }
            // Seven columns: larger digits do not fit a column and were replaced with "…".
            .dynamicTypeSize(...Self.largestInGrid)
            .accessibilityIdentifier("activity.calendar")
            WholeWords(AppLanguage.text("The marked days had reading, listening or phrase practice.")).font(.caption).foregroundStyle(Theme.textSecondary)
        }.activityCard(surface)
    }

    private var phraseList: some View {
        VStack(alignment: .leading, spacing: 16) {
            WholeWords(AppLanguage.text("What moved forward")).font(.headline)
            if report.phraseCount == 0 {
                label(AppLanguage.text("Practice phrases to see their progress here."), systemImage: "rectangle.on.rectangle")
                    .font(.subheadline).foregroundStyle(Theme.textSecondary).padding(.vertical, 20)
            }
            ForEach(Array(report.recentPhrases)) { record in
                let row = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(alignment: .top, spacing: 12))
                row {
                    VStack(alignment: .leading, spacing: 5) {
                        WholeWords(record.phrase).font(.subheadline.weight(.medium))
                        WholeWords(record.translation).font(.caption).foregroundStyle(Theme.textSecondary)
                        if record.origin == "manual" { Text("Manual change").font(.caption2).foregroundStyle(Theme.textSecondary) }
                    }
                    if !stacks { Spacer(minLength: 0) }
                    Text("\(record.fromLevel) → \(record.toLevel)").font(.caption.bold()).monospacedDigit()
                        .foregroundStyle(levelColor(record.toLevel)).padding(7)
                        .background(levelColor(record.toLevel).opacity(0.12), in: Capsule())
                }
                if record.id != report.recentPhrases.last?.id { Divider() }
            }
            if report.phraseCount > 10 { WholeWords(AppLanguage.text("Showing the 10 most recent phrases")).font(.caption).foregroundStyle(Theme.textSecondary) }
        }.activityCard(surface)
    }

    private var periodTitle: String {
        switch period {
        case .day: anchor.formatted(.dateTime.day().month(.wide).year().locale(dateLocale))
        case .month: anchor.formatted(.dateTime.month(.wide).year().locale(dateLocale))
        case .week: interval.start.formatted(.dateTime.day().month(.abbreviated).locale(dateLocale)) + " — "
            + calendar.date(byAdding: .day, value: -1, to: interval.end)!.formatted(.dateTime.day().month(.abbreviated).year().locale(dateLocale))
        }
    }
    private var comparison: String {
        let previous = report.previousWords
        guard previous > 0 else { return AppLanguage.text("First encounters in completed chapters") }
        let delta = Int((Double(report.words - previous) / Double(previous) * 100).rounded())
        return AppLanguage.format("%+d%% vs. the same part of the previous period", delta)
    }
    private func move(_ direction: Int) {
        anchor = calendar.date(byAdding: period.component, value: direction, to: interval.start)!
    }
    private func levelColor(_ level: Int) -> Color {
        switch level { case 1: Theme.textSecondary; case 2, 3: Theme.Answer.positiveText; default: accent }
    }
    private func duration(_ seconds: Double) -> String {
        let minutes = Int(seconds / 60)
        return minutes >= 60 ? AppLanguage.format("%d h %d min", minutes / 60, minutes % 60)
            : AppLanguage.format("%d min", minutes)
    }
    @MainActor private func loadCached(_ selection: ActivityReportRequest) async {
        do {
            let loaded = try await ActivityStatisticsCache.shared.report(container: context.container, request: selection)
            try Task.checkCancellation()
            guard selection == request else { return }
            report = loaded; preparedRequest = selection
            error = nil; loading = false
        } catch is CancellationError { } catch {
            guard selection == request else { return }
            self.error = error.interfaceText; loading = false
        }
    }

    /// Without an answer the card keeps what it showed.
    @MainActor private func refreshLimits() async {
        await PremiumModel.shared.refresh()
        await PremiumModel.shared.loadUsage()
    }

    @MainActor private func refresh() async {
        guard !refreshing else { return }
        refreshing = true
        defer { refreshing = false }
        do {
            let selection = request
            let loaded = try await ActivityStatisticsCache.shared.report(container: context.container, request: selection, refresh: true)
            // UIKit may cancel the refresh task as its gesture/control finishes. A successful
            // explicit load still replaces the cache and the visible results for this selection.
            if selection == request {
                report = loaded; preparedRequest = selection
                error = nil; loading = false
            } else { await loadCached(request) }
        } catch is CancellationError { } catch { self.error = error.interfaceText; loading = false }
    }
}

private extension View {
    func activityCard(_ color: Color) -> some View {
        padding(18).frame(maxWidth: .infinity, alignment: .leading)
            .background(color, in: RoundedRectangle(cornerRadius: 22))
    }
}
