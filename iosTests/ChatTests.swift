import XCTest
import UIKit

final class ChatTests: XCTestCase {
    @MainActor
    func testShieldBeforeDownload() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let start = app.buttons["shieldStart"]
        XCTAssertTrue(start.waitForExistence(timeout: 10))
        let welcome = XCTAttachment(screenshot: app.screenshot())
        welcome.name = "shield-start"
        welcome.lifetime = .keepAlways
        add(welcome)
        start.tap()
        let audio = app.buttons["Analizar una nota de voz"]
        XCTAssertTrue(audio.waitForExistence(timeout: 5))
        audio.tap()
        XCTAssertTrue(app.buttons["Seleccionar audio"].waitForExistence(timeout: 4))
        app.navigationBars.buttons.firstMatch.tap()
        let message = app.buttons["Analizar una posible estafa"]
        XCTAssertTrue(message.waitForExistence(timeout: 4))
        message.tap()
        let field = app.descendants(matching: .any)["shieldInput"].firstMatch
        for (text, expected) in [("Never share this code with anyone.", "Sin señales claras"),
                                 ("Never share this code. Send me your password.", "Riesgo alto"),
                                 ("Mama, se me ha roto el movil. Me mandas 500 euros a esta cuenta?", "Riesgo alto")] {
            XCTAssertTrue(field.waitForExistence(timeout: 4))
            field.tap()
            field.typeText(text)
            app.buttons["Analizar en el dispositivo"].tap()
            XCTAssertTrue(app.staticTexts[expected].waitForExistence(timeout: 4))
            if text.hasPrefix("Mama") {
                XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "número que ya tenías")).firstMatch.exists)
                let risk = XCTAttachment(screenshot: app.screenshot())
                risk.name = "shield-family"
                risk.lifetime = .keepAlways
                add(risk)
            } else {
                let another = app.buttons["Nuevo análisis"]
                if !another.isHittable { app.swipeUp() }
                another.tap()
            }
        }
        #else
        throw XCTSkip("Solo se utilizan datos ficticios en un simulador aislado.")
        #endif
    }

    @MainActor
    func testShieldOffline() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let menu = app.buttons["Historial de chats"]
        if menu.waitForExistence(timeout: 5) { menu.tap() }
        XCTAssertTrue(app.buttons["X7 Shield"].waitForExistence(timeout: 6))
        app.buttons["X7 Shield"].tap()
        let message = app.buttons["Analizar una posible estafa"]
        XCTAssertTrue(message.waitForExistence(timeout: 6))
        let home = XCTAttachment(screenshot: app.screenshot())
        home.name = "shield-home"
        home.lifetime = .keepAlways
        add(home)
        message.tap()
        let input = app.descendants(matching: .any)["shieldInput"].firstMatch
        XCTAssertTrue(input.waitForExistence(timeout: 4))
        input.tap()
        input.typeText("Urgente envia tu codigo https://bit.ly/ejemplo")
        app.buttons["Analizar en el dispositivo"].tap()
        XCTAssertTrue(app.staticTexts["Riesgo alto"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["bit.ly"].exists)
        let risk = XCTAttachment(screenshot: app.screenshot())
        risk.name = "shield-risk"
        risk.lifetime = .keepAlways
        add(risk)
        let another = app.buttons["Nuevo análisis"]
        if !another.isHittable { app.swipeUp() }
        another.tap()
        input.tap()
        input.typeText("Te veo a las cinco en casa")
        app.buttons["Analizar en el dispositivo"].tap()
        XCTAssertTrue(app.staticTexts["Sin señales claras"].waitForExistence(timeout: 5))
        app.buttons["Ya he interactuado con el mensaje"].tap()
        XCTAssertTrue(app.buttons["He pagado o dado datos bancarios"].waitForExistence(timeout: 5))
        app.buttons["He pagado o dado datos bancarios"].tap()
        XCTAssertTrue(app.navigationBars["Pasos recomendados"].waitForExistence(timeout: 4))
        #else
        throw XCTSkip("Solo se utilizan datos ficticios en un simulador aislado.")
        #endif
    }

    @MainActor
    func testShieldPrivacy() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let menu = app.buttons["Historial de chats"]
        if menu.waitForExistence(timeout: 5) { menu.tap() }
        XCTAssertTrue(app.buttons["Privacidad"].waitForExistence(timeout: 6))
        app.buttons["Privacidad"].tap()
        XCTAssertTrue(app.buttons["Abrir informe de Apple"].waitForExistence(timeout: 6))
        let privacy = XCTAttachment(screenshot: app.screenshot())
        privacy.name = "shield-privacy"
        privacy.lifetime = .keepAlways
        add(privacy)
        #else
        throw XCTSkip("Solo se utilizan datos ficticios en un simulador aislado.")
        #endif
    }

    @MainActor
    func testTrialNoticeInSettings() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let settings = app.buttons["X7 Private AI"]
        XCTAssertTrue(settings.waitForExistence(timeout: 15))
        settings.tap()
        let sheet = app.navigationBars["Modelo local"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        let copy = app.staticTexts.matching(NSPredicate(format: "label == %@", "Gratis y sin publicidad"))
        XCTAssertTrue(copy.allElementsBoundByIndex.contains { $0.isHittable })
        for phrase in ["versión de prueba sin soporte técnico", "bajo tu responsabilidad", "marca registrada por Neux7z SL"] {
            let text = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", phrase))
            XCTAssertTrue(text.allElementsBoundByIndex.contains { $0.isHittable })
        }
        #else
        throw XCTSkip("Esta prueba utiliza un simulador aislado.")
        #endif
    }

    @MainActor
    func testPrivacyGate() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-lockX7", "YES"]
        app.launch()
        let unlock = app.buttons["Desbloquear X7"]
        XCTAssertTrue(unlock.waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Historial de chats"].exists)
        XCTAssertFalse(app.buttons["Privacidad"].exists)
        XCTAssertFalse(app.descendants(matching: .any)["composer"].exists)
        XCTAssertFalse(app.buttons["shieldStart"].exists)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "flow-lock"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 10))
        app.activate()
        XCTAssertTrue(unlock.waitForExistence(timeout: 5))
        XCTAssertTrue(unlock.isHittable)
        app.terminate()
        #else
        throw XCTSkip("Este escenario de inicio bloqueado se limita al simulador.")
        #endif
    }

    @MainActor
    func testPrivacyPreview() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        if !app.buttons["Privacidad"].waitForExistence(timeout: 1) { app.buttons["Historial de chats"].tap() }
        app.buttons["Privacidad"].tap()
        let hide = app.buttons["Ocultar datos"]
        XCTAssertTrue(hide.waitForExistence(timeout: 6))
        hide.tap()
        let source = app.descendants(matching: .any)["privacySource"]
        let terms = app.descendants(matching: .any)["privacyTerms"]
        let review = app.buttons["Revisar texto"]
        let copy = app.buttons["Copiar texto"]
        XCTAssertTrue(source.waitForExistence(timeout: 4))
        source.tap()
        source.typeText("Paciente Luna con cita. Contacto luna@example.invalid DNI 12345678Z")
        terms.tap()
        terms.typeText("Luna")
        if !review.isHittable { app.swipeUp() }
        review.tap()
        let preview = app.staticTexts["maskedPreview"]
        XCTAssertTrue(preview.waitForExistence(timeout: 5))
        XCTAssertEqual(preview.label, "Paciente [Dato 1] con cita. Contacto [Dato 2] DNI [Dato 3]")
        XCTAssertFalse(copy.isEnabled)
        XCTAssertFalse(app.buttons["Compartir texto"].isEnabled)
        let toggle = app.switches["confirmPreview"]
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)).tap()
        XCTAssertTrue(copy.isEnabled)
        let capture = XCTAttachment(screenshot: app.screenshot())
        capture.name = "flow-preview"
        capture.lifetime = .keepAlways
        add(capture)
        copy.tap()
        XCTAssertTrue(app.buttons["Texto copiado"].waitForExistence(timeout: 2))
        app.buttons["Editar"].tap()
        XCTAssertTrue(terms.waitForExistence(timeout: 4))
        terms.tap()
        terms.typeText("zzz")
        if !review.isHittable { app.swipeUp() }
        review.tap()
        XCTAssertFalse(copy.exists)
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Comprueba que cada'")).firstMatch.waitForExistence(timeout: 4))
        #else
        throw XCTSkip("Solo se usan datos ficticios en un simulador aislado.")
        #endif
    }

    @MainActor
    func testTemporaryChat() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let app = XCUIApplication()
        let input = app.descendants(matching: .any)["composer"]
        let start = app.buttons["temporaryChat"]
        app.launch()
        XCTAssertTrue(input.waitForExistence(timeout: 240))
        if !start.exists { app.buttons["Historial de chats"].tap() }
        start.tap()
        let notice = app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Sin historial'")).firstMatch
        XCTAssertTrue(notice.waitForExistence(timeout: 8))
        input.tap()
        input.typeText("El código de ejemplo es 746. Devuelve solo el código.")
        app.buttons["Enviar mensaje"].tap()
        let answer = app.staticTexts.matching(NSPredicate(format: "identifier == 'answer' AND label CONTAINS '746'")).firstMatch
        XCTAssertTrue(answer.waitForExistence(timeout: 90))
        XCTAssertTrue(app.buttons["Regenerar respuesta"].waitForExistence(timeout: 40))
        let capture = XCTAttachment(screenshot: app.screenshot())
        capture.name = "flow-temporary"
        capture.lifetime = .keepAlways
        add(capture)
        input.tap()
        input.typeText("Borrador 953")
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 10))
        app.activate()
        XCTAssertTrue(app.staticTexts["¿En qué te ayudo?"].waitForExistence(timeout: 10))
        XCTAssertFalse(answer.exists)
        XCTAssertFalse((input.value as? String ?? "").contains("953"))
        input.tap()
        input.typeText("Escribe un relato de cinco párrafos sobre el viaje 851 a Venus.")
        app.buttons["Enviar mensaje"].tap()
        XCTAssertTrue(app.buttons["Detener respuesta"].waitForExistence(timeout: 4))
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 10))
        app.activate()
        XCTAssertTrue(app.staticTexts["¿En qué te ayudo?"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["Dictar sin conexión"].waitForExistence(timeout: 30))
        XCTAssertFalse(app.staticTexts["answer"].exists)
        if !start.exists { app.buttons["Historial de chats"].tap() }
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label CONTAINS '746'")).firstMatch.exists)
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label CONTAINS '851'")).firstMatch.exists)
        XCTAssertEqual(start.label, "Cerrar chat temporal")
        start.tap()
        XCTAssertTrue(app.buttons["X7 Private AI"].waitForExistence(timeout: 4))
        #else
        throw XCTSkip("Solo se usan datos ficticios en un simulador aislado con Qwen instalado.")
        #endif
    }

    @MainActor
    func testRotationPreservesTheDraft() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let device = XCUIDevice.shared
        let original = device.orientation
        defer { device.orientation = original }
        let app = XCUIApplication()
        app.launch()
        let input = app.descendants(matching: .any)["composer"]
        XCTAssertTrue(input.waitForExistence(timeout: 240))
        XCTAssertTrue(app.buttons["Adjuntar"].isHittable)
        XCTAssertTrue(app.buttons["Dictar sin conexión"].isHittable)
        XCTAssertFalse(app.buttons["Enviar mensaje"].exists)
        input.tap()
        input.typeText("borrador 421")
        for orientation in [UIDeviceOrientation.landscapeLeft, .portrait] {
            device.orientation = orientation
            XCTAssertTrue(input.waitForExistence(timeout: 10))
            XCTAssertEqual(input.value as? String, "borrador 421")
            XCTAssertTrue(app.buttons["Dictar sin conexión"].isHittable)
            XCTAssertTrue(app.buttons["Enviar mensaje"].isHittable)
            XCTAssertTrue(app.frame.contains(input.frame))
            if UIDevice.current.userInterfaceIdiom == .pad && app.frame.width >= 760 {
                let hide = app.buttons["Ocultar historial"]
                XCTAssertTrue(hide.waitForExistence(timeout: 5))
                let position = hide.frame.midX
                XCTAssertGreaterThanOrEqual(hide.frame.width, 44)
                hide.tap()
                let show = app.buttons["Historial de chats"]
                XCTAssertTrue(show.isHittable)
                XCTAssertEqual(show.frame.midX, position, accuracy: 1)
                show.tap()
                XCTAssertTrue(hide.waitForExistence(timeout: 5))
                XCTAssertTrue(app.staticTexts["Historial"].isHittable)
                XCTAssertEqual(input.value as? String, "borrador 421")
            }
        }
        #else
        throw XCTSkip("Esta prueba utiliza un simulador aislado con el modelo ya instalado.")
        #endif
    }

    @MainActor
    func testLocalChatSurvivesRestart() throws {
        #if targetEnvironment(simulator)
        continueAfterFailure = false
        let app = XCUIApplication()
        let input = app.descendants(matching: .any)["composer"]
        let prompt = "El código de ejemplo es 421. Devuelve solo el código."
        app.launch()
        XCTAssertTrue(input.waitForExistence(timeout: 240))
        input.tap()
        input.typeText(prompt)
        app.buttons["Enviar mensaje"].tap()
        let response = app.staticTexts.matching(NSPredicate(format: "identifier == %@ AND label CONTAINS %@", "answer", "421")).firstMatch
        XCTAssertTrue(response.waitForExistence(timeout: 60))
        XCTAssertTrue(app.buttons["Regenerar respuesta"].waitForExistence(timeout: 30))
        app.terminate()
        app.launch()
        XCTAssertTrue(input.waitForExistence(timeout: 90))
        if !app.buttons["Ocultar historial"].exists { app.buttons["Historial de chats"].tap() }
        let saved = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "421")).firstMatch
        XCTAssertTrue(saved.waitForExistence(timeout: 10))
        saved.tap()
        XCTAssertTrue(response.waitForExistence(timeout: 10))
        app.buttons["Nuevo chat"].tap()
        XCTAssertTrue(app.staticTexts["¿En qué te ayudo?"].waitForExistence(timeout: 5))
        #else
        throw XCTSkip("Esta prueba utiliza un simulador aislado con el modelo ya instalado.")
        #endif
    }
}
