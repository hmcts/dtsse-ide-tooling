import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const [mode, libDir, ...rest] = process.argv.slice(2);
const docx = await import(pathToFileURL(path.join(libDir, 'docx.mjs')).href);
const schema = await import(pathToFileURL(path.join(libDir, 'schema.mjs')).href);

function dump(file) {
    try {
        const template = docx.readTemplate(file);
        const tree = docx.templateInstructions(template);
        const { root, warnings, refs } = schema.inferSchema(tree);
        const parts = template.parts.map((p) => ({
            name: p.name,
            length: p.xml.length,
            sha256: crypto.createHash('sha256').update(p.xml, 'utf8').digest('hex'),
        }));
        return { file, parts, tree, schema: { root, warnings, refs } };
    } catch (e) {
        return { file, error: e instanceof docx.DocxError ? e.message : 'internal' };
    }
}

if (mode === 'pack') {
    const [src, out] = rest;
    docx.pack(src, out);
} else {
    const [listFile, outFile] = rest;
    const files = fs.readFileSync(listFile, 'utf8').split('\n').filter(Boolean);
    const fd = fs.openSync(outFile, 'w');
    for (const file of files) fs.writeSync(fd, `${JSON.stringify(dump(file))}\n`);
    fs.closeSync(fd);
}
