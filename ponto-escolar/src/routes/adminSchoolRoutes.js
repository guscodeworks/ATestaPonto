"use strict";

const { Router } = require("express");
const { restringirCapacidadeDiretoriaDoBody } = require("../middlewares/adminScope");
const { previewSchool, createSchool } = require("../controllers/adminSchoolController");

const router = Router();

router.post(
  "/preview",
  restringirCapacidadeDiretoriaDoBody("escola.criar"),
  previewSchool
);

router.post(
  "/",
  restringirCapacidadeDiretoriaDoBody("escola.criar"),
  createSchool
);

module.exports = router;
