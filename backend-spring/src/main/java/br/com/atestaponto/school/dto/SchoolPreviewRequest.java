package br.com.atestaponto.school.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record SchoolPreviewRequest(
        @NotBlank @Size(max = 150) String nome,
        @JsonProperty("diretoria_ensino_id")
        @JsonDeserialize(using = StrictIntegerDeserializer.class)
        @NotNull @Positive @Max(4294967295L) Long diretoriaEnsinoId,
        @NotBlank String cep,
        @JsonProperty("codigo_inep") String codigoInep,
        @JsonProperty("raio_permitido_metros")
        @JsonDeserialize(using = StrictIntegerDeserializer.class)
        @Positive @Max(2147483647L) Long raioPermitidoMetros) {
}
