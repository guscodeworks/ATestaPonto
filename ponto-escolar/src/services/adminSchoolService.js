"use strict";

const { requestSpring } = require("../integrations/springBackendClient");
const { AppError } = require("../utils/errors");

async function postSchool(path, body) {
  try {
    const response = await requestSpring(path, {
      method: "POST",
      body,
    });
    return { status: response.status, body: await response.json() };
  } catch (_error) {
    throw new AppError("Servico de escolas indisponivel", {
      statusCode: 502,
      code: "SCHOOL_SERVICE_UNAVAILABLE",
    });
  }
}

function previewSchool(body) {
  return postSchool("/internal/escolas/preview", body);
}

function createSchool(body) {
  return postSchool("/internal/escolas", body);
}

module.exports = { previewSchool, createSchool };
