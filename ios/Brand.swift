import SwiftUI

extension Color {
    init(hex: UInt32) {
        self.init(.sRGB, red: Double(hex >> 16) / 255, green: Double((hex >> 8) & 255) / 255,
                  blue: Double(hex & 255) / 255, opacity: 1)
    }
    static let panel = Color(hex: 0xF8F9FA)
    static let raised = Color(hex: 0xF1F2F4)
    static let border = Color(hex: 0xDEE0E4)
    static let copy = Color(hex: 0x1A1B1E)
    static let muted = Color(hex: 0x626771)
    static let action = Color(hex: 0x215BBA)
    static let leaf = Color(hex: 0x057467)
    static let amber = Color(hex: 0xA1620E)
}

extension Font {
    static func titleFace(_ size: CGFloat) -> Font {
        .custom("Inter-Regular", size: size, relativeTo: .title2).weight(.semibold)
    }
    static func inter(_ size: CGFloat) -> Font { .custom("Inter-Regular", size: size, relativeTo: .body) }
    static let measure = Font.custom("IBMPlexMono-Medium", size: 12, relativeTo: .caption)
}

struct ResponseIndicator: View {
    @Environment(\.accessibilityReduceMotion) private var reduce

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 24, paused: reduce)) { time in
            Canvas { context, size in
                let t = reduce ? 0 : time.date.timeIntervalSinceReferenceDate * 1.5
                context.translateBy(x: size.width / 2, y: size.height / 2)
                let scale = min(size.width, size.height) / 142
                context.scaleBy(x: scale, y: scale)
                let gradient = Gradient(colors: [Color(hex: 0x294BD1), Color(hex: 0x548EF8),
                                                 Color(hex: 0x4BB3E4), Color(hex: 0x335DE5)])
                let shade = GraphicsContext.Shading.linearGradient(gradient, startPoint: CGPoint(x: -48, y: -26),
                                                                    endPoint: CGPoint(x: 52, y: 30))
                let count = 15
                let steps = 42
                var ring = context
                ring.rotate(by: .radians(t))
                for i in 0..<count {
                    var path = Path()
                    let v = 2 * Double.pi * Double(i) / Double(count) + t
                    for j in 0..<steps {
                        let a = 2 * Double.pi * Double(j) / Double(steps)
                        let r = 47 + 5.1 * sin(3 * a + t) + 12 * cos(2 * a + v)
                        let x = r * cos(a) + 6.7 * cos(3 * a + v)
                        let y = (0.84 + 0.045 * sin(t)) * r * sin(a) + 11 * sin(2 * a + v) - 5.8 * cos(2 * a - t)
                        if j == 0 { path.move(to: CGPoint(x: x, y: y)) }
                        else { path.addLine(to: CGPoint(x: x, y: y)) }
                    }
                    path.closeSubpath()
                    ring.opacity = 0.49 + 0.26 * cos(v - t * 3)
                    ring.stroke(path, with: shade, lineWidth: 2)
                }
            }
        }
        .accessibilityHidden(true)
    }
}

struct X7Mark: View {
    var body: some View {
        Canvas { context, size in
            let scale = min(size.width / 803, size.height / 240)
            context.translateBy(x: size.width / 2, y: size.height / 2)
            context.scaleBy(x: scale, y: scale)
            context.translateBy(x: -671.5, y: -439)
            Self.drawMark(&context)
        }
        .accessibilityHidden(true)
    }

    private static func drawMark(_ context: inout GraphicsContext) {
        let shapes: [[CGFloat]] = [
            [270,319,391,319,485,403,452,435,485,465,385,559,270,559,425,435],
            [697,319,604,319,515,403,547,435,515,465,612,559,716,559,573,435],
            [739,319,1038,319,1073,360,859,559,754,559,967,374,679,374]
        ]
        for coords in shapes {
            var path = Path()
            path.move(to: CGPoint(x: coords[0], y: coords[1]))
            for i in stride(from: 2, to: coords.count, by: 2) {
                path.addLine(to: CGPoint(x: coords[i], y: coords[i+1]))
            }
            path.closeSubpath()
            context.fill(path, with: .color(.action))
        }
        context.stroke(Path(ellipseIn: CGRect(x: 477, y: 411, width: 46, height: 46)),
                       with: .color(.action), lineWidth: 13)
    }
}
