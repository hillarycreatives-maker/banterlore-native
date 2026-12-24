import test from "node:test";
import assert from "node:assert/strict";
import { isMusicClipWithinCatalogBounds } from "./music-clip-validation.mjs";

test("accepts default and shorter clips inside the approved catalog range", () => {
  assert.equal(isMusicClipWithinCatalogBounds(12, 42, 12, 42, 180), true);
  assert.equal(isMusicClipWithinCatalogBounds(18.5, 27.25, 12, 42, 180), true);
});

test("rejects a clip that starts before the approved catalog range", () => {
  assert.equal(isMusicClipWithinCatalogBounds(11.99, 20, 12, 42, 180), false);
});

test("rejects a clip that ends after the approved catalog range", () => {
  assert.equal(isMusicClipWithinCatalogBounds(40, 42.01, 12, 42, 180), false);
});

test("rejects clips longer than 30 seconds or beyond the track duration", () => {
  assert.equal(isMusicClipWithinCatalogBounds(12, 42.001, 12, 50, 180), false);
  assert.equal(isMusicClipWithinCatalogBounds(170, 181, 0, 180, 180), false);
});

test("rejects non-finite requests and invalid catalog bounds", () => {
  assert.equal(isMusicClipWithinCatalogBounds(Number.NaN, 20, 0, 30, 180), false);
  assert.equal(isMusicClipWithinCatalogBounds(0, 10, 12, 42, 180), false);
  assert.equal(isMusicClipWithinCatalogBounds(12, 20, 42, 12, 180), false);
  assert.equal(isMusicClipWithinCatalogBounds(12, 20, 12, 42, 40), false);
});
