import Foundation

enum LocalError: String, LocalizedError {
    case missing = "Descarga Qwen 3.5 4B y visión una sola vez. Podrás conversar, analizar fotos y dictar sin conexión."
    case digest = "El archivo no coincide con Qwen 3.5 4B verificado."
    case memory = "No hay suficiente memoria para abrir Qwen. Cierra otras apps y vuelve a intentarlo."
    case inference = "El motor no pudo validar la respuesta."
    case attachment = "No se pudo leer el adjunto. Usa una imagen o un documento local compatible de hasta 16 MB."
    case voiceNote = "No se pudo transcribir. Elige un audio local con voz de hasta 16 MB en un formato compatible."
    case vision = "Activa las fotos en Adjuntar y vuelve a elegir el archivo."
    case storage = "Falta espacio en el dispositivo. Libera almacenamiento para continuar."
    case download = "Descarga interrumpida. Comprueba el Wi-Fi y el espacio disponible."
    case invalidDownload = "La verificación falló. Se descartó el archivo. Vuelve a descargarlo."
    var errorDescription: String? { rawValue }
}
