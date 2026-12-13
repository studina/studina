import { StrictMode } from 'react'
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import DocumentsPage from './DocumentsPage'
import { resetUploadQueues } from '../lib/uploadQueue'
import { setSession } from '../lib/session'

function jsonResponse(body, { ok = true, status = 200 } = {}) {
  return Promise.resolve({
    ok,
    status,
    json: () => Promise.resolve(body),
  })
}

// La pantalla de carga dura lo que tarda el pedido al backend, así que acá se va
// enseguida; el margen extra es sólo para que un runner lento no la haga fallar.
const afterLoading = { timeout: 3000 }

describe('DocumentsPage', () => {
  // El header Authorization lo pone apiFetch a partir de la sesión del módulo, así que
  // hay que abrirla: el prop `user` sólo sirve para saber que hay alguien logueado.
  beforeEach(() => {
    setSession({ token: 'token-a' })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    // La cola de subidas es de módulo (sobrevive al desmontaje), así que hay que
    // vaciarla entre casos.
    resetUploadQueues()
  })

  it('carga únicamente la materia pedida y envía el token del usuario', async () => {
    const fetchMock = vi.fn(() => jsonResponse({
      data: [{
        id: 'file-a',
        filename: 'Apunte_de_Redes.pdf',
        tags: ['redes'],
      }],
      errors: [],
    }))
    vi.stubGlobal('fetch', fetchMock)

    render(
      <StrictMode>
        <DocumentsPage
          subject={{ id: 3, name: 'Redes' }}
          user={{ userId: 'user-a', token: 'token-a' }}
          onFilesLoaded={vi.fn()}
          onBack={vi.fn()}
          onOpenFile={vi.fn()}
        />
      </StrictMode>,
    )

    expect(
      await screen.findByText('Apunte_de_Redes.pdf', {}, afterLoading),
    ).toBeInTheDocument()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/files/list?subjectId=3',
      { headers: { Authorization: 'Bearer token-a' } },
    )
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1))
  })

  it('no intenta consultar documentos sin una sesión autenticada', () => {
    const fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)

    render(
      <DocumentsPage
        subject={{ id: 3, name: 'Redes' }}
        user={null}
        onFilesLoaded={vi.fn()}
        onBack={vi.fn()}
        onOpenFile={vi.fn()}
      />,
    )

    expect(fetchMock).not.toHaveBeenCalled()
    expect(screen.getByText('Subí tus primeros materiales')).toBeInTheDocument()
  })

  it('agrega a la lista un documento subido correctamente', async () => {
    const stored = []
    const fetchMock = vi.fn((url) => {
      if (url.startsWith('/api/files/list')) {
        return jsonResponse({ data: [...stored], errors: [] })
      }
      if (url === '/api/files/upload') {
        stored.push({ id: 'new-file', filename: 'Nuevo_apunte.pdf', tags: [] })
        return jsonResponse({ id: 'new-file', filename: 'Nuevo_apunte.pdf' })
      }
      throw new Error(`Request inesperada: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const user = userEvent.setup()

    render(
      <DocumentsPage
        subject={{ id: 3, name: 'Redes' }}
        user={{ userId: 'user-a', token: 'token-a' }}
        onFilesLoaded={vi.fn()}
        onBack={vi.fn()}
        onOpenFile={vi.fn()}
      />,
    )

    await screen.findByText('Subí tus primeros materiales', {}, afterLoading)
    const file = new File(['contenido'], 'Nuevo_apunte.pdf', { type: 'application/pdf' })
    await user.upload(screen.getByLabelText('＋ Agregar documento'), file)

    // Una sola fila: la del documento ya subido. La de "en curso" desaparece al
    // terminar, y el modal de tags que antes repetía el nombre ya no se abre acá.
    expect(await screen.findAllByText('Nuevo_apunte.pdf')).toHaveLength(1)
    expect(screen.queryByText('Dina lo está procesando...')).not.toBeInTheDocument()
    const uploadCall = fetchMock.mock.calls.find(([url]) => url === '/api/files/upload')
    expect(uploadCall[1].headers.Authorization).toBe('Bearer token-a')
    expect(uploadCall[1].body.get('subjectId')).toBe('3')
    expect(uploadCall[1].body.get('file').name).toBe('Nuevo_apunte.pdf')
  })

  it('muestra el error del backend cuando un documento no puede procesarse', async () => {
    const fetchMock = vi.fn((url) => {
      if (url.startsWith('/api/files/list')) {
        return jsonResponse({ data: [], errors: [] })
      }
      if (url === '/api/files/upload') {
        return jsonResponse(
          { error: 'El PDF no contiene texto legible' },
          { ok: false, status: 500 },
        )
      }
      throw new Error(`Request inesperada: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const user = userEvent.setup()

    render(
      <DocumentsPage
        subject={{ id: 3, name: 'Redes' }}
        user={{ userId: 'user-a', token: 'token-a' }}
        onFilesLoaded={vi.fn()}
        onBack={vi.fn()}
        onOpenFile={vi.fn()}
      />,
    )

    await screen.findByText('Subí tus primeros materiales', {}, afterLoading)
    const file = new File(['contenido'], 'Imagen_escaneada.pdf', { type: 'application/pdf' })
    await user.upload(screen.getByLabelText('＋ Agregar documento'), file)

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Imagen_escaneada.pdf: El PDF no contiene texto legible',
    )
    expect(screen.getByText('Subí tus primeros materiales')).toBeInTheDocument()
  })

  it('explica que el nombre está duplicado cuando el backend responde 409', async () => {
    const fetchMock = vi.fn((url) => {
      if (url.startsWith('/api/files/list')) {
        return jsonResponse({ data: [], errors: [] })
      }
      if (url === '/api/files/upload') {
        return jsonResponse(
          { error: 'Ya existe un archivo con el nombre "Repetido.pdf" en esta materia' },
          { ok: false, status: 409 },
        )
      }
      throw new Error(`Request inesperada: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const user = userEvent.setup()

    render(
      <DocumentsPage
        subject={{ id: 3, name: 'Redes' }}
        user={{ userId: 'user-a', token: 'token-a' }}
        onFilesLoaded={vi.fn()}
        onBack={vi.fn()}
        onOpenFile={vi.fn()}
      />,
    )

    await screen.findByText('Subí tus primeros materiales', {}, afterLoading)
    await user.upload(
      screen.getByLabelText('＋ Agregar documento'),
      new File(['contenido'], 'Repetido.pdf', { type: 'application/pdf' }),
    )

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Ya existe un archivo con el nombre "Repetido.pdf" en esta materia',
    )
  })

  it('rechaza un PDF que no puede indexarse para Dina', async () => {
    const fetchMock = vi.fn((url) => {
      if (url.startsWith('/api/files/list')) {
        return jsonResponse({ data: [], errors: [] })
      }
      if (url === '/api/files/upload') {
        return jsonResponse(
          {
            error: 'No se pudo extraer texto del documento',
            fileStored: false,
          },
          { ok: false, status: 422 },
        )
      }
      throw new Error(`Request inesperada: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const user = userEvent.setup()

    render(
      <DocumentsPage
        subject={{ id: 3, name: 'Redes' }}
        user={{ userId: 'user-a', token: 'token-a' }}
        onFilesLoaded={vi.fn()}
        onBack={vi.fn()}
        onOpenFile={vi.fn()}
      />,
    )

    await screen.findByText('Subí tus primeros materiales', {}, afterLoading)
    await user.upload(
      screen.getByLabelText('＋ Agregar documento'),
      new File([''], 'Vacio.pdf', { type: 'application/pdf' }),
    )

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Vacio.pdf: No se pudo extraer texto del documento',
    )
    expect(screen.queryByText('Vacio.pdf')).not.toBeInTheDocument()
  })

  it('muestra cada archivo elegido en la lista, grisado, hasta que termina de procesarse', async () => {
    // La primera subida se deja pendiente para poder observar el estado
    // intermedio: sin esto sólo se vería el resultado final.
    let resolveFirstUpload
    const firstUpload = new Promise((resolve) => {
      resolveFirstUpload = resolve
    })
    const uploads = []
    const stored = []
    const fetchMock = vi.fn((url, options) => {
      if (url.startsWith('/api/files/list')) {
        return jsonResponse({ data: [...stored], errors: [] })
      }
      if (url === '/api/files/upload') {
        const uploadedName = options.body.get('file').name
        uploads.push(uploadedName)
        if (uploads.length === 1) return firstUpload
        stored.push({ id: 'file-b', filename: uploadedName, tags: [] })
        return jsonResponse({ id: 'file-b', filename: uploadedName })
      }
      throw new Error(`Request inesperada: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const user = userEvent.setup()

    render(
      <DocumentsPage
        subject={{ id: 3, name: 'Redes' }}
        user={{ userId: 'user-a', token: 'token-a' }}
        onFilesLoaded={vi.fn()}
        onBack={vi.fn()}
        onOpenFile={vi.fn()}
      />,
    )

    await screen.findByText('Subí tus primeros materiales', {}, afterLoading)
    await user.upload(screen.getByLabelText('＋ Agregar documento'), [
      new File(['contenido'], 'Unidad_1.pdf', { type: 'application/pdf' }),
      new File(['contenido'], 'Unidad_2.pdf', { type: 'application/pdf' }),
    ])

    // Los dos ocupan su lugar desde el principio, y se procesan de a uno: sólo el
    // que está en el fetch dice que Dina lo tiene; el otro espera su turno.
    expect(await screen.findByText('Unidad_1.pdf')).toBeInTheDocument()
    expect(screen.getByText('Unidad_2.pdf')).toBeInTheDocument()
    expect(screen.getByText('Dina lo está procesando...')).toBeInTheDocument()
    expect(screen.getByText('En espera...')).toBeInTheDocument()
    expect(screen.queryByText('Subí tus primeros materiales')).not.toBeInTheDocument()
    expect(uploads).toEqual(['Unidad_1.pdf'])

    stored.push({ id: 'file-a', filename: 'Unidad_1.pdf', tags: [] })
    resolveFirstUpload({
      ok: true,
      status: 200,
      json: () => Promise.resolve({ id: 'file-a', filename: 'Unidad_1.pdf' }),
    })

    // Al terminar no queda ninguna fila en curso y los dos son documentos reales.
    await waitFor(() => {
      expect(screen.queryByText('Dina lo está procesando...')).not.toBeInTheDocument()
    })
    expect(screen.queryByText('En espera...')).not.toBeInTheDocument()
    expect(screen.getAllByText('Unidad_1.pdf')).toHaveLength(1)
    expect(screen.getAllByText('Unidad_2.pdf')).toHaveLength(1)
    expect(uploads).toEqual(['Unidad_1.pdf', 'Unidad_2.pdf'])
  })
  it('sigue procesando los archivos aunque el usuario salga y vuelva a Documentos', async () => {
    // Las dos subidas se dejan pendientes a mano para poder salir de la sección
    // en medio del procesamiento.
    let resolveFirstUpload
    let resolveSecondUpload
    const firstUpload = new Promise((resolve) => { resolveFirstUpload = resolve })
    const secondUpload = new Promise((resolve) => { resolveSecondUpload = resolve })
    const uploads = []
    // Lo que el backend ya tiene guardado cuando se vuelve a pedir la lista.
    const stored = []
    const fetchMock = vi.fn((url, options) => {
      if (url.startsWith('/api/files/list')) {
        return jsonResponse({ data: [...stored], errors: [] })
      }
      if (url === '/api/files/upload') {
        uploads.push(options.body.get('file').name)
        return uploads.length === 1 ? firstUpload : secondUpload
      }
      throw new Error(`Request inesperada: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const user = userEvent.setup()
    const props = {
      subject: { id: 3, name: 'Redes' },
      user: { userId: 'user-a', token: 'token-a' },
      onFilesLoaded: vi.fn(),
      onBack: vi.fn(),
      onOpenFile: vi.fn(),
    }

    const { unmount } = render(<DocumentsPage {...props} />)

    await screen.findByText('Subí tus primeros materiales', {}, afterLoading)
    await user.upload(screen.getByLabelText('＋ Agregar documento'), [
      new File(['contenido'], 'Unidad_1.pdf', { type: 'application/pdf' }),
      new File(['contenido'], 'Unidad_2.pdf', { type: 'application/pdf' }),
    ])
    expect(await screen.findByText('Unidad_1.pdf')).toBeInTheDocument()

    // El usuario se va a otra pantalla en medio del procesamiento.
    unmount()

    resolveFirstUpload({
      ok: true,
      status: 200,
      json: () => Promise.resolve({ id: 'file-a', filename: 'Unidad_1.pdf' }),
    })

    // Sin nadie mirando, el primero terminó y el segundo arrancó igual.
    await waitFor(() =>
      expect(uploads).toEqual(['Unidad_1.pdf', 'Unidad_2.pdf']),
    )
    stored.push(
      { id: 'file-a', filename: 'Unidad_1.pdf', tags: [] },
      // Directus guarda el segundo antes de terminar la indexación y la IA.
      { id: 'file-b', filename: 'Unidad_2.pdf', tags: [] },
    )

    // Al volver: el que terminó ya es un documento y el otro sigue en curso.
    render(<DocumentsPage {...props} />)

    expect(
      await screen.findByText('Unidad_1.pdf', {}, afterLoading),
    ).toBeInTheDocument()
    expect(screen.getAllByText('Unidad_2.pdf')).toHaveLength(1)
    expect(screen.getByText('Dina lo está procesando...')).toBeInTheDocument()
    expect(screen.getByText('1 documento · 1 en curso')).toBeInTheDocument()
    expect(uploads).toEqual(['Unidad_1.pdf', 'Unidad_2.pdf'])

    resolveSecondUpload({
      ok: true,
      status: 200,
      json: () => Promise.resolve({ id: 'file-b', filename: 'Unidad_2.pdf' }),
    })

    // El aviso llega a la pantalla que está montada ahora, sin recargar nada.
    await waitFor(() => {
      expect(screen.queryByText('Dina lo está procesando...')).not.toBeInTheDocument()
    })
    expect(screen.getAllByText('Unidad_1.pdf')).toHaveLength(1)
    expect(screen.getAllByText('Unidad_2.pdf')).toHaveLength(1)
  })

  it('conserva el archivo previo cuando se intenta subir otro con el mismo nombre', async () => {
    let finishUpload
    const upload = new Promise((resolve) => { finishUpload = resolve })
    vi.stubGlobal('fetch', vi.fn((url) => url === '/api/files/upload'
      ? upload
      : jsonResponse({ data: [{ id: 'existing', filename: 'Repetido.pdf', tags: [] }] })))
    const user = userEvent.setup()
    const onOpenFile = vi.fn()
    render(<DocumentsPage subject={{ id: 3, name: 'Redes' }}
      user={{ token: 'token-a' }} onOpenFile={onOpenFile} />)
    await screen.findByText('Repetido.pdf', {}, afterLoading)

    await user.upload(screen.getByLabelText('＋ Agregar documento'),
      new File(['nuevo contenido'], 'Repetido.pdf', { type: 'application/pdf' }))
    expect(screen.getAllByText('Repetido.pdf')).toHaveLength(2)
    await user.click(screen.getByText('→'))
    expect(onOpenFile).toHaveBeenCalledWith(expect.objectContaining({ id: 'existing' }))

    await act(async () => finishUpload({ ok: false, status: 409,
      json: async () => ({ error: 'Ya existe un archivo con ese nombre' }) }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Ya existe un archivo')
    expect(screen.getAllByText('Repetido.pdf')).toHaveLength(1)
  })

  it('descarta un listado anterior a la finalización de una subida', async () => {
    let finishUpload
    let finishOldList
    const upload = new Promise((resolve) => { finishUpload = resolve })
    const oldList = new Promise((resolve) => { finishOldList = resolve })
    let calls = 0
    vi.stubGlobal('fetch', vi.fn((url) => {
      if (url === '/api/files/upload') return upload
      calls += 1
      if (calls === 1) return jsonResponse({ data: [] })
      if (calls === 2) return oldList
      return jsonResponse({ data: [] })
    }))
    const user = userEvent.setup()
    const props = { subject: { id: 3, name: 'Redes' }, user: { token: 'token-a' } }
    const { unmount } = render(<DocumentsPage {...props} />)
    await screen.findByText('Subí tus primeros materiales', {}, afterLoading)
    await user.upload(screen.getByLabelText('＋ Agregar documento'),
      new File(['contenido'], 'Fallido.pdf', { type: 'application/pdf' }))
    unmount()
    render(<DocumentsPage {...props} />)
    await waitFor(() => expect(calls).toBe(2))
    await act(async () => finishUpload({ ok: false, status: 422,
      json: async () => ({ error: 'No se pudo extraer texto', fileStored: false }) }))
    await screen.findByText('Subí tus primeros materiales', {}, afterLoading)
    expect(screen.getByRole('alert')).toHaveTextContent('No se pudo extraer texto')
    await act(async () => finishOldList({ ok: true, status: 200,
      json: async () => ({ data: [{ id: 'removed', filename: 'Fallido.pdf', tags: [] }] }) }))
    expect(screen.queryByText('Fallido.pdf')).not.toBeInTheDocument()
    expect(calls).toBe(3)
  })
})
