import { format } from '@scalar/kotlin-fmt'

export const languages = [
    { name: 'Kotlin', parsers: ['kotlin'], extensions: ['.kt', '.kts'] },
]

export const parsers = {
    kotlin: {
        astFormat: 'formatted-kotlin',
        locStart: () => 0,
        locEnd: (node) => node.sourceLength,
        async parse(source, options) {
            return {
                sourceLength: source.length,
                formatted: await format(source, {
                    style: 'kotlinlang',
                    removeUnusedImports: false,
                    maxWidth: options.printWidth,
                }),
            }
        },
    },
}

export const printers = {
    'formatted-kotlin': {
        print: (path) => path.getValue().formatted,
    },
}
