// `kind` conecta cada tarjeta con la pantalla que abre.
const tools = [
	{ kind: 'flashcards', icon: '🃏', label: 'Flashcards', description: 'Tarjetas de repaso generadas desde tus apuntes.', color: 'tool-green' },
	{ kind: 'quiz', icon: '📝', label: 'Cuestionario', description: 'Preguntas y respuestas para autoevaluarte.', color: 'tool-teal' },
	{ kind: 'trueFalse', icon: '✅', label: 'Verdadero o falso', description: 'Afirmaciones para decidir si son ciertas o no.', color: 'tool-mint' },
	{ kind: 'openQuestions', icon: '✍️', label: 'Preguntas abiertas', description: 'Respondé con tus palabras y Dina corrige tu respuesta.', color: 'tool-rose' },
]

export default tools
