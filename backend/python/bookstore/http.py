from functools import wraps

import requests
from flask import Flask, g, request
from werkzeug.exceptions import HTTPException


class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status


def create_app(name):
    app = Flask(name)
    app.config["MAX_CONTENT_LENGTH"] = 32_768

    @app.errorhandler(ApiError)
    def handle_api_error(error):
        return {"error": str(error)}, error.status

    @app.errorhandler(HTTPException)
    def handle_http_error(error):
        response = error.get_response()
        response.set_data(app.json.dumps({"error": error.description}))
        response.mimetype = "application/json"
        return response

    @app.after_request
    def prevent_caching(response):
        response.headers["Cache-Control"] = "no-store"
        return response

    return app


def json_object():
    value = request.get_json()
    if not isinstance(value, dict):
        raise ApiError(400, "A JSON object is required")
    return value


def require_user(auth_url, *roles):
    def decorate(handler):
        @wraps(handler)
        def wrapped(*args, **kwargs):
            authorization = request.headers.get("Authorization")
            if not authorization:
                raise ApiError(401, "Valid authentication token required")
            try:
                response = requests.get(
                    f"{auth_url}/api/session",
                    headers={"Authorization": authorization},
                    timeout=(1, 3),
                )
                if response.status_code == 401:
                    raise ApiError(401, "Session is invalid")
                response.raise_for_status()
                g.user = response.json()["user"]
            except (requests.RequestException, ValueError, KeyError) as error:
                raise ApiError(503, "User service temporarily unavailable") from error

            if g.user["role"] not in roles:
                raise ApiError(403, "This action is unavailable for your role")
            return handler(*args, **kwargs)

        return wrapped

    return decorate
