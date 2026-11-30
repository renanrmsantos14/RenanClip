// node --test desktop/tests  (destaque da busca: mesma regra do núcleo, sem acento e sem maiúsculas)
'use strict';
const test = require('node:test');
const assert = require('node:assert');
const HL = require('../ui/hl.js');

const pick = (s, hits) => hits.map(([a, b]) => s.slice(a, b));

test('acha sem acento e marca o trecho original', () => {
  const s = 'Reunião de Conciliação às 14h';
  assert.deepStrictEqual(pick(s, HL.findAll(s, 'conciliacao')), ['Conciliação']);
  assert.deepStrictEqual(pick(s, HL.findAll(s, 'REUNIÃO')), ['Reunião']);
  assert.deepStrictEqual(pick(s, HL.findAll(s, 'as 14')), ['às 14']);
});

test('todas as ocorrências; busca vazia não marca nada', () => {
  assert.strictEqual(HL.findAll('nota, Nota, NOTA', 'nota').length, 3);
  assert.deepStrictEqual(HL.findAll('qualquer', '  '), []);
  assert.deepStrictEqual(HL.findAll('', 'x'), []);
});

test('texto decomposto (NFD) e emoji não desalinham o destaque', () => {
  const s = 'ok 📌 Càfé pronto';
  assert.deepStrictEqual(pick(s, HL.findAll(s, 'cafe')), ['Càfé']);
});

test('recorte centraliza a ocorrência longe do início', () => {
  const s = 'x'.repeat(500) + ' boleto vencido ' + 'y'.repeat(500);
  const r = HL.snippet(s, 'boleto', 140);
  assert.ok(r.text.startsWith('…') && r.text.endsWith('…'));
  assert.ok(r.text.length <= 142);
  assert.deepStrictEqual(pick(r.text, r.hits), ['boleto']);
});

test('sem ocorrência mostra o começo', () => {
  const r = HL.snippet('abc def', 'zzz', 140);
  assert.strictEqual(r.text, 'abc def');
  assert.deepStrictEqual(r.hits, []);
});

test('recorte não esconde o trecho atrás de linhas anteriores', () => {
  const s = 'linha um\nlinha dois\nlinha três\nlinha quatro\no boleto vence hoje';
  const r = HL.snippet(s, 'boleto', 400);
  assert.strictEqual(r.text, '…o boleto vence hoje');
  assert.deepStrictEqual(pick(r.text, r.hits), ['boleto']);
  assert.strictEqual(HL.snippet('pedido 123 boleto', 'boleto', 400).text, 'pedido 123 boleto'); // perto do início: sem corte
});
