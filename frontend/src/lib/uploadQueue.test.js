import { afterEach, describe, expect, it, vi } from 'vitest'
import { enqueueUploads, getUploadQueue, resetUploadQueues, subscribeToUploads } from './uploadQueue'
import { setSession } from './session'

/** Lanza un beforeunload y contesta si el navegador preguntaría antes de salir. */
function wouldWarnOnUnload() {
	const event = new Event('beforeunload', { cancelable: true })
	window.dispatchEvent(event)
	return event.defaultPrevented
}

function fileNamed(name) {
	return new File(['contenido'], name, { type: 'application/pdf' })
}

describe('uploadQueue', () => {
	afterEach(() => {
		vi.unstubAllGlobals()
		resetUploadQueues()
	})

	it('avisa al recargar durante la subida y conserva advertencias al finalizar', async () => {
		// Recargar aborta el fetch y la cola vive en memoria: lo único que evita perder la
		// subida es preguntar antes, porque después ya no hay nada que recuperar.
		let finishUpload
		const uploading = new Promise((resolve) => {
			finishUpload = resolve
		})
		vi.stubGlobal('fetch', vi.fn(() => uploading))
		setSession({ token: 'token-a' })
		const onUploaded = vi.fn()
		const unsubscribe = subscribeToUploads(3, { onUploaded })

		expect(wouldWarnOnUnload()).toBe(false)

		const running = enqueueUploads({ subjectId: 3, files: [fileNamed('Apunte.pdf')] })
		expect(wouldWarnOnUnload()).toBe(true)

		finishUpload({
			ok: true,
			status: 200,
			json: () => Promise.resolve({ id: 'file-a', filename: 'Apunte.pdf',
				topicDetectionWarning: 'No se pudieron detectar temas' }),
		})
		await running

		// Terminada la subida el aviso se va solo: molestar sin motivo sería peor.
		expect(wouldWarnOnUnload()).toBe(false)
		expect(onUploaded).toHaveBeenCalledWith({ id: 'file-a', filename: 'Apunte.pdf' })
		expect(getUploadQueue(3).error).toBe('Advertencia: Apunte.pdf: No se pudieron detectar temas')
		unsubscribe()
	})

	it('no avisa cuando no hay nada subiendo', () => {
		expect(getUploadQueue(3).pending).toEqual([])
		expect(wouldWarnOnUnload()).toBe(false)
	})
})
