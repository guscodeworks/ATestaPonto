"use strict";

const adminSchoolService = require("../services/adminSchoolService");

async function previewSchool(req, res, next) {
  try {
    const result = await adminSchoolService.previewSchool(req.body);
    res.set("Cache-Control", "no-store");
    return res.status(result.status).json(result.body);
  } catch (error) {
    return next(error);
  }
}

async function createSchool(req, res, next) {
  try {
    const result = await adminSchoolService.createSchool(req.body);
    res.set("Cache-Control", "no-store");
    return res.status(result.status).json(result.body);
  } catch (error) {
    return next(error);
  }
}

module.exports = { previewSchool, createSchool };
