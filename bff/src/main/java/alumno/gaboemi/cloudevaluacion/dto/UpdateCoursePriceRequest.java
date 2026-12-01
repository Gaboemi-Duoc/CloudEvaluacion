package alumno.gaboemi.cloudevaluacion.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record UpdateCoursePriceRequest(
    @NotNull @Min(0) Integer price
) {}