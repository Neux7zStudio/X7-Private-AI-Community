#include "X7Privacy.hpp"
#include "X7Review.h"

#include <cstdlib>
#include <iostream>

using x7::privacy::Preview;

namespace {
int checks = 0;
void check(bool condition, const char *description) {
    if (!condition) {
        std::cerr << "Failed: " << description << '\n';
        std::exit(EXIT_FAILURE);
    }
    ++checks;
}
}

int main() {
    const std::string draft = "Cita de Ágata Pruebas, DNI 00000000T. Escribe a prueba+uno@example.invalid "
                              "o llama al +34 000 000 000. Ágata Pruebas, diagnóstico de ejemplo.";
    auto review = Preview::prepare(draft, {"Ágata Pruebas", "diagnóstico de ejemplo"});
    check(review.has_value(), "prepare a marked draft");
    const auto &masked = review->maskedText();
    for (auto part : {"Ágata", "Pruebas", "000", "00T", "+34", "prueba+", "example.invalid", "diagnóstico"})
        check(masked.find(part) == masked.npos, "no original marked values or contacts in preview");
    check(review->restoreForDisplay(masked) == draft, "round trip");
    const auto begin = masked.find("[X7:");
    const auto end = masked.find(']', begin);
    check(begin != masked.npos && end != masked.npos, "label delimiters");
    const auto token = masked.substr(begin, end - begin + 1);
    check(masked.find(token, end + 1) != masked.npos, "reuse the label within one draft");
    check(review->restoreForDisplay("Hola " + token) == "Hola Ágata Pruebas", "restore a new answer");
    auto other = Preview::prepare("Cita de Otra Persona", {"Otra Persona"});
    check(other && !other->restoreForDisplay(token), "reject a different draft's label");
    check(!review->restoreForDisplay(token + " [X7:invented:1]"), "reject a forged label without partial results");
    check(!review->restoreForDisplay(token.substr(0, token.size() - 1)), "reject a truncated label");
    check(!Preview::prepare("Texto " + token), "reject a reserved label in the source");

    for (auto contact : {"X0000000Z", "00000000-T", "Y-0000000-J", "(000) 000-0000", "000\u00a0000\u202f000",
                         "nombre.apellido@correo.invalid", "joël@ejemplo.invalid", "000.000.000"}) {
        const auto example = Preview::prepare(contact);
        check(example && example->maskedText().front() == '[' && example->maskedText().back() == ']',
              "mask complete contact");
        check(example->restoreForDisplay(example->maskedText()) == contact, "recover contact exactly");
    }
    auto clinical = Preview::prepare("Paciente de 42 años con diabetes.");
    check(clinical && clinical->maskedText() == "Paciente de 42 años con diabetes.",
          "unmarked medical facts stay visible for review");
    auto overlap = Preview::prepare("東京 Ágata Pruebas fin", {"Ágata", "gata Pruebas"});
    check(overlap && overlap->maskedText().find("Pruebas") == std::string::npos &&
          overlap->restoreForDisplay(overlap->maskedText()) == "東京 Ágata Pruebas fin", "overlapping marks");
    check(!Preview::prepare("Ágata", {"otra"}), "reject missing private terms");
    check(!Preview::prepare("Ágata", {"\xc3"}), "reject broken character boundaries");
    check(!Preview::prepare("prueba", {""}), "reject empty marks");
    check(!Preview::prepare(std::string("uno\0dos", 7)), "reject embedded NUL");
    check(!Preview::prepare(std::string(65537, 'x')), "reject an oversized draft");
    check(!review->restoreForDisplay(std::string(65537, 'x')), "reject an oversized answer");
    const std::string large(40000, '1');
    auto longNumber = Preview::prepare(large);
    check(longNumber && !longNumber->restoreForDisplay(longNumber->maskedText() + longNumber->maskedText()),
          "limit expansion on restoration");
    uint8_t bytes[65536] = {};
    auto protect = [&](const std::string &text, const std::string &terms = "", int capacity = 65536) {
        return x7_review(reinterpret_cast<const uint8_t *>(text.data()), static_cast<int>(text.size()),
                         reinterpret_cast<const uint8_t *>(terms.data()), static_cast<int>(terms.size()),
                         bytes, capacity);
    };
    auto preview = [&](int length) {
        return length > 0 ? std::string(reinterpret_cast<const char *>(bytes), length) : std::string();
    };
    check(preview(protect("ES00 0000 0000 0000 0000 0000")) == "[Dato 1]", "mask full IBAN");
    check(preview(protect("áGATA y Ágata tienen prueba@ejemplo.invalid", " Ágata \n")) ==
          "[Dato 1] y [Dato 2] tienen [Dato 3]", "manual terms with Latin capitals");
    check(preview(protect("Jairo y Jairo", "Jairo")) == "[Dato 1] y [Dato 1]", "repeated labels");
    check(preview(protect("Ejemplo, texto reservado", "Ejemplo\ntexto reservado")) ==
          "[Dato 1], [Dato 2]", "more than one manual term");
    check(protect("Aviso de prueba") == 0, "no unmasked export");
    check(protect("[Dato 1] o 00000000T") < 0, "reject embedded export marker");
    check(protect("00000000T", "ausente") < 0, "fail closed when a marked term is missing");
    check(protect("00000000T", "", 4) < 0, "never return partial output");
    check(protect("00000000T", std::string(8193, 'a')) < 0, "reject oversized term buffer");
    check(protect(std::string("Test\0Test", 9)) < 0, "reject embedded zero");
    std::cout << checks << " checks passed\n";
}
