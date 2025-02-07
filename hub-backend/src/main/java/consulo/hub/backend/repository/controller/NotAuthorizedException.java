package consulo.hub.backend.repository.controller;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
* @author VISTALL
* @since 2024-11-09
*/
@ResponseStatus(value = HttpStatus.UNAUTHORIZED)
class NotAuthorizedException extends RuntimeException
{
}
