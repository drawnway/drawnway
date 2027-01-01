import DrawnwayCore
import SwiftUI

/// The limit of the road the vehicle is on, as a sign of the country. An estimate is told apart by
/// a "~" and a dashed edge, never by color alone.
struct LimitSign: View {
    let limit: RoadLimit
    let american: Bool
    let units: Units

    private var number: String { String(Shown.speed(Double(limit.kph), units)) }

    var body: some View {
        Text(limit.estimated ? "~\(number)" : number)
            .font(.system(size: limit.estimated ? 20 : 24, weight: .heavy, design: .rounded))
            .monospacedDigit()
            .minimumScaleFactor(0.6)
            .lineLimit(1)
            .foregroundStyle(.black)
            .padding(8)
            .frame(width: american ? 50 : 60, height: 60)
            .background { edge }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(
                limit.estimated
                    ? L("road_limit_estimated_spoken", spoken) : L("road_limit_spoken", spoken))
    }

    private var spoken: String { "\(number) \(Shown.speedUnit(units))" }

    @ViewBuilder private var edge: some View {
        let dash: [CGFloat] = limit.estimated ? [5, 4] : []
        if american {
            RoundedRectangle(cornerRadius: 9).fill(.white)
            RoundedRectangle(cornerRadius: 9).inset(by: 3)
                .strokeBorder(.black, style: StrokeStyle(lineWidth: 2.5, dash: dash))
        } else {
            Circle().fill(.white)
            Circle().inset(by: 1).strokeBorder(Palette.red, style: StrokeStyle(lineWidth: 6, dash: dash))
        }
    }
}

/// Asks for a way back to the line, and tells why the last tap gave none.
struct WayBackOffer: View {
    let wayBack: WayBack

    var body: some View {
        VStack(spacing: 8) {
            Button(wayBack.asking ? L("road_finding") : L("way_back"), action: wayBack.ask)
                .buttonStyle(MainButton())
                .disabled(wayBack.asking)
            if let problem = wayBack.problem {
                Button(action: wayBack.dismiss) {
                    Label(problem.text, systemImage: "exclamationmark.circle.fill")
                        .font(.headline)
                        .padding(.horizontal, 16)
                        .frame(minHeight: 44)
                        .background(.regularMaterial, in: .capsule)
                }
                .buttonStyle(.plain)
                .accessibilityHint(L("close"))
            }
        }
        .onChange(of: wayBack.problem) { _, problem in
            if let problem { AccessibilityNotification.Announcement(problem.text).post() }
        }
        .onDisappear(perform: wayBack.dismiss)
    }
}
